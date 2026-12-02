package com.fairtix.auth.application;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.fairtix.audit.application.AuditService;
import com.fairtix.notifications.application.NotificationPreferenceService;
import com.fairtix.users.application.UserEmailLookup;
import com.fairtix.users.domain.User;
import com.fairtix.users.dto.LoginRequest;
import com.fairtix.users.dto.RegisterRequest;
import com.fairtix.users.infrastructure.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class AuthService {

  private static final Logger log = LoggerFactory.getLogger(AuthService.class);

  private final UserRepository userRepository;
  private final PasswordEncoder passwordEncoder;
  private final JwtService jwtService;
  private final LoginAttemptService loginAttemptService;
  private final RecaptchaService recaptchaService;
  private final NotificationPreferenceService notificationPreferenceService;
  private final EmailVerificationService emailVerificationService;
  private final AuditService auditService;
  private final TransactionTemplate transactionTemplate;
  private final RegistrationPolicy registrationPolicy;
  private final UserEmailLookup userEmailLookup;

  private static final Pattern UPPERCASE = Pattern.compile("[A-Z]");
  private static final Pattern LOWERCASE = Pattern.compile("[a-z]");
  private static final Pattern DIGIT = Pattern.compile("[0-9]");
  private static final Pattern SPECIAL = Pattern.compile("[^a-zA-Z0-9]");
  private static final int MIN_PASSWORD_LENGTH = 8;

  public AuthService(UserRepository userRepository,
      PasswordEncoder passwordEncoder,
      JwtService jwtService,
      LoginAttemptService loginAttemptService,
      RecaptchaService recaptchaService,
      NotificationPreferenceService notificationPreferenceService,
      EmailVerificationService emailVerificationService,
      AuditService auditService,
      PlatformTransactionManager transactionManager,
      RegistrationPolicy registrationPolicy,
      UserEmailLookup userEmailLookup) {
    this.userEmailLookup = userEmailLookup;
    this.transactionTemplate = new TransactionTemplate(transactionManager);
    this.registrationPolicy = registrationPolicy;
    this.userRepository = userRepository;
    this.passwordEncoder = passwordEncoder;
    this.jwtService = jwtService;
    this.loginAttemptService = loginAttemptService;
    this.recaptchaService = recaptchaService;
    this.notificationPreferenceService = notificationPreferenceService;
    this.emailVerificationService = emailVerificationService;
    this.auditService = auditService;
  }

  /**
   * Not {@code @Transactional}: the user commits first (one connection, audit in the
   * same transaction), and only then is the verification token written and the email
   * sent. A token written before the commit can't see the user row (foreign key).
   *
   * <p>The refresh token commits with the user, before the email: a reset or deletion
   * that lands during the send then revokes it like any other session.
   */
  public LoginTokens register(RegisterRequest request) {
    RegistrationPolicy.Decision decision = registrationPolicy.check(request.email());
    if (!decision.allowed()) {
      // No transaction is open, so the REQUIRES_NEW audit takes one connection.
      // The detail names the mode only: no address from an anonymous caller.
      tryAudit(null, "REGISTRATION_BLOCKED", "mode=" + registrationPolicy.mode());
      throw new RegistrationClosedException();
    }
    validatePasswordStrength(request.password());

    // Case-insensitive, like the allowlist: otherwise CASE@… and Case@… each create
    // another account (pre-verified, in allowlist mode). A concurrent registration of a case
    // variant that passes this check too is stopped by V57's unique index (409 DATA_CONFLICT).
    String email = UserEmailLookup.normalize(request.email().trim());
    if (userRepository.existsByEmailIgnoreCase(email)) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "User already exists");
    }

    String passwordHash = passwordEncoder.encode(request.password());
    record Registered(User user, String refreshToken) {}
    Registered registered = transactionTemplate.execute(status -> {
      User created = new User();
      // Stored trimmed and lower-cased, as comp stubs are, so one address has one spelling.
      created.setEmail(email);
      created.setPassword(passwordHash);
      created.setEmailVerified(decision.preVerified());
      userRepository.saveAndFlush(created);
      notificationPreferenceService.createDefault(created.getId());
      auditService.logInCurrentTransaction(created.getId(), "USER_REGISTERED", "USER",
          created.getId(), null);
      return new Registered(created, jwtService.generateRefreshToken(created.getId()));
    });
    User user = registered.user();

    try {
      if (!user.isEmailVerified()) {
        emailVerificationService.sendVerificationEmail(user);
      }
    } catch (Exception e) {
      // Don't fail registration if email delivery fails; the user can resend.
      // Exception type only: a mail failure's message can quote the address.
      log.error("Failed to send verification email userId={} error={}", user.getId(),
          e.getClass().getSimpleName());
    }

    String accessToken = jwtService.generateToken(
        user.getId(),
        user.getEmail(),
        user.getRole().name());
    return new LoginTokens(accessToken, registered.refreshToken());
  }

  /** The access JWT and the raw refresh token of a successful login. */
  public record LoginTokens(String accessToken, String refreshToken) {}

  public LoginTokens login(LoginRequest request) {
    String email = request.email();

    // Check lockout before anything else
    if (loginAttemptService.isLocked(email)) {
      throw new AccountLockedException(loginAttemptService.getRemainingLockoutSeconds(email));
    }

    // After 3 failures, captcha is required; validate before password check
    long failedAttempts = loginAttemptService.getAttemptCount(email);
    if (recaptchaService.isCaptchaRequired(failedAttempts)) {
      recaptchaService.assertValidToken(request.recaptchaToken());
    }

    // Ignoring case when exactly one account matches, else the exact match only. The
    // lockout above is keyed on the lower-cased address, so case variants share one count.
    User user = userEmailLookup.findForSignIn(email).orElse(null);

    if (user == null || user.isDeleted()
        || !passwordEncoder.matches(request.password(), user.getPassword())) {
      throw failedLogin(email, user);
    }

    // The password was checked against a hash read without a lock. A reset that committed
    // since then makes the submitted password stale: no session for it.
    String refreshToken = issueRefreshTokenIfPasswordUnchanged(user);
    if (refreshToken == null) {
      throw failedLogin(email, user);
    }

    // Successful login — reset attempts
    loginAttemptService.resetAttempts(email);
    auditService.log(user.getId(), "USER_LOGIN", "USER", user.getId(), null);

    String accessToken = jwtService.generateToken(
        user.getId(),
        user.getEmail(),
        user.getRole().name());
    return new LoginTokens(accessToken, refreshToken);
  }

  /**
   * Issues the refresh token in one short transaction, only if the account is live and its
   * password hash is still the one the login verified. A password reset or deletion updates
   * the user row, then deletes the account's refresh tokens, in one transaction. The share lock
   * orders this against it: one that updated the row first makes this read wait and then see
   * the new hash; one that starts later waits for this commit, so its delete also takes the
   * token issued here. Runs only after a password check passed, so anonymous callers can't
   * hold connections with it.
   */
  private String issueRefreshTokenIfPasswordUnchanged(User user) {
    return transactionTemplate.execute(status -> {
      boolean unchanged = userRepository.findLivePasswordHashForShare(user.getId())
          .filter(hash -> hash.equals(user.getPassword()))
          .isPresent();
      return unchanged ? jwtService.generateRefreshToken(user.getId()) : null;
    });
  }

  private ResponseStatusException failedLogin(String email, User user) {
    long failures = loginAttemptService.recordFailure(email);
    auditFailedLogin(user, failures);
    return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
  }

  /**
   * Audits a failed login against the account when the email matched one, else
   * with no user. Details carry counts only, never the submitted email or
   * password. {@code log} is REQUIRES_NEW, so the row survives the 401; a failed
   * audit write is logged at error and never turns the 401 into a 500.
   */
  private void auditFailedLogin(User user, long failures) {
    UUID userId = user != null ? user.getId() : null;
    int max = loginAttemptService.getMaxAttempts();
    tryAudit(userId, "LOGIN_FAILED", "failed_attempts=" + failures + " max=" + max);
    if (failures == max) {
      tryAudit(userId, "ACCOUNT_LOCKED", "failed_attempts=" + failures);
    }
  }

  private void tryAudit(UUID userId, String action, String details) {
    try {
      auditService.log(userId, action, "USER", userId, details);
    } catch (RuntimeException e) {
      log.error("Audit write failed: action={} user={} error={}",
          action, userId, e.getClass().getSimpleName());
    }
  }

  private void validatePasswordStrength(String password) {
    if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
      throw new WeakPasswordException(
          "Password must be at least " + MIN_PASSWORD_LENGTH + " characters long");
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
