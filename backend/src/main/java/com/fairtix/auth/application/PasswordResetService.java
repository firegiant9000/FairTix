package com.fairtix.auth.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.auth.infrastructure.RefreshTokenRepository;
import com.fairtix.common.AfterCommit;
import com.fairtix.notifications.application.EmailTemplateService;
import com.fairtix.notifications.application.NotificationGate;
import com.fairtix.notifications.domain.NotificationCategory;
import com.fairtix.users.application.UserEmailLookup;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);

    private static final int TOKEN_EXPIRY_HOURS = 1;
    private static final int RATE_LIMIT_MAX = 3;
    private static final Duration RATE_LIMIT_WINDOW = Duration.ofMinutes(15);
    private static final String RATE_KEY_PREFIX = "pwd_reset_rate:";

    private static final Pattern UPPERCASE = Pattern.compile("[A-Z]");
    private static final Pattern LOWERCASE = Pattern.compile("[a-z]");
    private static final Pattern DIGIT = Pattern.compile("[0-9]");
    private static final Pattern SPECIAL = Pattern.compile("[^a-zA-Z0-9]");
    private static final int MIN_PASSWORD_LENGTH = 8;

    private final PasswordResetTokenRepository tokenRepository;
    private final UserRepository userRepository;
    private final NotificationGate notificationGate;
    private final EmailTemplateService emailTemplateService;
    private final LoginAttemptService loginAttemptService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;
    private final RedissonClient redissonClient;
    private final String baseUrl;
    private final UserEmailLookup userEmailLookup;
    private final RefreshTokenRepository refreshTokenRepository;

    public PasswordResetService(
            PasswordResetTokenRepository tokenRepository,
            UserRepository userRepository,
            NotificationGate notificationGate,
            EmailTemplateService emailTemplateService,
            LoginAttemptService loginAttemptService,
            PasswordEncoder passwordEncoder,
            AuditService auditService,
            RedissonClient redissonClient,
            @Value("${app.base-url}") String baseUrl,
            UserEmailLookup userEmailLookup,
            RefreshTokenRepository refreshTokenRepository) {
        this.userEmailLookup = userEmailLookup;
        this.refreshTokenRepository = refreshTokenRepository;
        this.tokenRepository = tokenRepository;
        this.userRepository = userRepository;
        this.notificationGate = notificationGate;
        this.emailTemplateService = emailTemplateService;
        this.loginAttemptService = loginAttemptService;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
        this.redissonClient = redissonClient;
        this.baseUrl = baseUrl;
    }

    /**
     * Initiates a password reset for the given email.
     * Always returns without error — never reveals whether the email is registered.
     */
    @Transactional
    public void requestReset(String email) {
        checkRateLimit(email);

        // As login: ignoring case when exactly one account matches, else the exact match only,
        // so an ambiguous address never resets someone else's password. The mail goes to the
        // address stored on the account, not the one typed.
        User user = userEmailLookup.findForSignIn(email).orElse(null);

        // Return silently if user doesn't exist or is deleted — don't leak email existence
        if (user == null || user.isDeleted()) {
            // No address: staging logs at debug, and this one may belong to a deleted account.
            log.debug("Password reset requested for an unknown or deleted account");
            return;
        }

        // Invalidate any existing tokens for this user — one active token at a time
        tokenRepository.deleteByUserId(user.getId());

        PasswordResetToken token = new PasswordResetToken();
        token.setUserId(user.getId());
        token.setToken(UUID.randomUUID().toString());
        token.setExpiresAt(Instant.now().plus(TOKEN_EXPIRY_HOURS, ChronoUnit.HOURS));
        tokenRepository.save(token);

        String link = baseUrl + "/reset-password?token=" + token.getToken();
        String html = emailTemplateService.buildPasswordResetEmail(user.getEmail(), link);

        try {
            notificationGate.sendEmail(user.getId(), NotificationCategory.PASSWORD_RESET,
                    user.getEmail(), "Reset your FairTix password", html);
        } catch (Exception e) {
            // User id and exception type only: a mail failure's message can quote the address.
            log.error("Failed to send password reset email userId={} error={}", user.getId(),
                    e.getClass().getSimpleName());
            // Don't fail the request — token is saved, user can retry
        }

        try {
            auditService.log(user.getId(), "PASSWORD_RESET_REQUESTED", "USER", user.getId(), null);
        } catch (Exception e) {
            log.warn("Failed to write audit log for password reset request userId={}", user.getId());
        }
    }

    /**
     * Resets the user's password using a valid reset token.
     */
    @Transactional
    public void resetPassword(String tokenValue, String newPassword) {
        // Locked, so the token is single-use under concurrency: a second reset with the same
        // token waits for this one and then sees used_at set.
        PasswordResetToken token = tokenRepository.findAndLockByToken(tokenValue)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or expired reset token"));

        if (token.isUsed()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reset token has already been used");
        }
        if (token.isExpired()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reset token has expired");
        }

        validatePasswordStrength(newPassword);

        // Locked: the save below rewrites every column, so an unlocked read would write a
        // deletion that committed meanwhile back out (original email, deleted_at NULL).
        User user = userRepository.findAndLockById(token.getUserId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        if (user.isDeleted()) {
            // Same answer as an unknown token: don't reveal that the account was deleted.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or expired reset token");
        }

        user.setPassword(passwordEncoder.encode(newPassword));
        userRepository.save(user);

        // A reset is how a user locks out whoever has their password: sign out every session.
        // Access tokens are stateless and last up to 15 minutes; refresh tokens end here.
        refreshTokenRepository.deleteAllByUserId(user.getId());

        token.setUsedAt(Instant.now());
        tokenRepository.save(token);

        // On this connection, not REQUIRES_NEW: the user row is locked from the password
        // update on, and a second pooled connection must not be needed while it is.
        // An audit failure rolls the reset back.
        auditService.logInCurrentTransaction(user.getId(), "PASSWORD_RESET_COMPLETED", "USER",
                user.getId(), null);

        // Clear any login lockout once the new password is committed, so the user can log
        // in at once. After commit: no Redis round trip while the row lock is held, and a
        // rolled-back reset leaves the lockout in place.
        String email = user.getEmail();
        AfterCommit.run("clear login lockout after password reset userId=" + user.getId(),
                () -> loginAttemptService.resetAttempts(email));
    }

    private void checkRateLimit(String email) {
        // The folding the account lookup honours, so every spelling of one address shares a count.
        String key = RATE_KEY_PREFIX + UserEmailLookup.normalize(email);
        RAtomicLong counter = redissonClient.getAtomicLong(key);
        long count = counter.incrementAndGet();
        if (count == 1) {
            counter.expire(RATE_LIMIT_WINDOW);
        }
        if (count > RATE_LIMIT_MAX) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many password reset requests. Please try again later.");
        }
    }

    private void validatePasswordStrength(String password) {
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            throw new WeakPasswordException("Password must be at least " + MIN_PASSWORD_LENGTH + " characters long");
        }
        if (!UPPERCASE.matcher(password).find()) {
            throw new WeakPasswordException("Password must contain at least one uppercase letter");
        }
        if (!LOWERCASE.matcher(password).find()) {
            throw new WeakPasswordException("Password must contain at least one lowercase letter");
        }
        if (!DIGIT.matcher(password).find()) {
            throw new WeakPasswordException("Password must contain at least one digit");
        }
        if (!SPECIAL.matcher(password).find()) {
            throw new WeakPasswordException("Password must contain at least one special character");
        }
    }
}
