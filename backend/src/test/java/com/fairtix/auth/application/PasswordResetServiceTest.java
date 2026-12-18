package com.fairtix.auth.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.auth.infrastructure.RefreshTokenRepository;
import com.fairtix.notifications.application.EmailTemplateService;
import com.fairtix.notifications.application.NotificationGate;
import com.fairtix.notifications.domain.NotificationCategory;
import com.fairtix.users.application.UserEmailLookup;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.redisson.api.RAtomicLong;
import org.redisson.api.RedissonClient;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class PasswordResetServiceTest {

    private static final String EMAIL = "Reset.User@example.com";
    private static final String RATE_KEY = "pwd_reset_rate:reset.user@example.com";
    private static final String TOKEN = "fake-reset-token-1";
    private static final String STRONG_PASSWORD = "NewPassw0rd!";

    private PasswordResetTokenRepository tokenRepository;
    private UserRepository userRepository;
    private NotificationGate notificationGate;
    private EmailTemplateService emailTemplateService;
    private LoginAttemptService loginAttemptService;
    private PasswordEncoder passwordEncoder;
    private AuditService auditService;
    private RedissonClient redissonClient;
    private RAtomicLong counter;
    private UserEmailLookup userEmailLookup;
    private RefreshTokenRepository refreshTokenRepository;

    private PasswordResetService service;

    @BeforeEach
    void setUp() {
        tokenRepository = mock(PasswordResetTokenRepository.class);
        userRepository = mock(UserRepository.class);
        notificationGate = mock(NotificationGate.class);
        emailTemplateService = mock(EmailTemplateService.class);
        loginAttemptService = mock(LoginAttemptService.class);
        passwordEncoder = mock(PasswordEncoder.class);
        auditService = mock(AuditService.class);
        redissonClient = mock(RedissonClient.class);
        counter = mock(RAtomicLong.class);
        userEmailLookup = mock(UserEmailLookup.class);
        refreshTokenRepository = mock(RefreshTokenRepository.class);

        when(redissonClient.getAtomicLong(anyString())).thenReturn(counter);
        when(counter.incrementAndGet()).thenReturn(1L);

        service = new PasswordResetService(tokenRepository, userRepository, notificationGate,
                emailTemplateService, loginAttemptService, passwordEncoder, auditService,
                redissonClient, "https://app.example.com", userEmailLookup, refreshTokenRepository);
    }

    private static User user(String email) {
        User u = new User();
        u.setId(UUID.randomUUID());
        u.setEmail(email);
        u.setPassword("old-hash");
        return u;
    }

    private static PasswordResetToken token(UUID userId, Instant expiresAt, Instant usedAt) {
        PasswordResetToken t = new PasswordResetToken();
        t.setUserId(userId);
        t.setToken(TOKEN);
        t.setExpiresAt(expiresAt);
        t.setUsedAt(usedAt);
        return t;
    }

    private void assertNoResetSideEffects() {
        verifyNoInteractions(passwordEncoder, refreshTokenRepository, auditService, loginAttemptService,
                userRepository);
        verify(tokenRepository, never()).save(any());
        verify(tokenRepository, never()).deleteByUserId(any());
    }

    // ---- requestReset: rate limit ----

    @Test
    void requestReset_firstCallSetsFifteenMinuteWindowOnNormalizedKey() {
        when(userEmailLookup.findForSignIn(EMAIL)).thenReturn(Optional.empty());

        service.requestReset(EMAIL);

        verify(redissonClient).getAtomicLong(RATE_KEY);
        verify(counter).expire(Duration.ofMinutes(15));
    }

    @Test
    void requestReset_secondAndThirdCallsDoNotResetWindowAndAreAllowed() {
        when(userEmailLookup.findForSignIn(EMAIL)).thenReturn(Optional.empty());
        when(counter.incrementAndGet()).thenReturn(2L, 3L);

        service.requestReset(EMAIL);
        service.requestReset(EMAIL);

        verify(counter, never()).expire(any(Duration.class));
        verify(userEmailLookup, org.mockito.Mockito.times(2)).findForSignIn(EMAIL);
    }

    @Test
    void requestReset_fourthCallInWindowIs429AndDoesNothingElse() {
        when(counter.incrementAndGet()).thenReturn(4L);

        assertThatThrownBy(() -> service.requestReset(EMAIL))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.getReason())
                            .isEqualTo("Too many password reset requests. Please try again later.");
                });

        verify(counter, never()).expire(any(Duration.class));
        verifyNoInteractions(userEmailLookup, tokenRepository, notificationGate, emailTemplateService,
                auditService);
    }

    // ---- requestReset: unknown / deleted user ----

    @Test
    void requestReset_unknownUserReturnsSilentlyWithNoTokenAndNoMail() {
        when(userEmailLookup.findForSignIn(EMAIL)).thenReturn(Optional.empty());

        assertThatCode(() -> service.requestReset(EMAIL)).doesNotThrowAnyException();

        verifyNoInteractions(tokenRepository, notificationGate, emailTemplateService, auditService);
    }

    @Test
    void requestReset_deletedUserReturnsSilentlyWithNoTokenAndNoMail() {
        User deleted = user("deleted@example.com");
        deleted.setDeletedAt(Instant.now().minusSeconds(60));
        when(userEmailLookup.findForSignIn(EMAIL)).thenReturn(Optional.of(deleted));

        assertThatCode(() -> service.requestReset(EMAIL)).doesNotThrowAnyException();

        verifyNoInteractions(tokenRepository, notificationGate, emailTemplateService, auditService);
    }

    // ---- requestReset: known user ----

    @Test
    void requestReset_knownUserReplacesTokenSavesOneAndMailsStoredAddress() {
        User known = user("stored@example.com");
        when(userEmailLookup.findForSignIn(EMAIL)).thenReturn(Optional.of(known));
        when(emailTemplateService.buildPasswordResetEmail(anyString(), anyString())).thenReturn("<html/>");

        Instant before = Instant.now();
        service.requestReset(EMAIL);
        Instant after = Instant.now();

        InOrder order = inOrder(tokenRepository);
        order.verify(tokenRepository).deleteByUserId(known.getId());
        ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
        order.verify(tokenRepository).save(saved.capture());
        verifyNoMoreInteractions(tokenRepository);

        PasswordResetToken t = saved.getValue();
        assertThat(t.getUserId()).isEqualTo(known.getId());
        assertThat(t.getToken()).isNotBlank();
        assertThat(t.getUsedAt()).isNull();
        assertThat(t.getExpiresAt())
                .isBetween(before.plus(Duration.ofMinutes(59)), after.plus(Duration.ofMinutes(61)));

        // The mail goes to the address stored on the account, with a link carrying the token.
        verify(emailTemplateService).buildPasswordResetEmail("stored@example.com",
                "https://app.example.com/reset-password?token=" + t.getToken());
        verify(notificationGate).sendEmail(eq(known.getId()), eq(NotificationCategory.PASSWORD_RESET),
                eq("stored@example.com"), anyString(), eq("<html/>"));
        verify(auditService).log(known.getId(), "PASSWORD_RESET_REQUESTED", "USER", known.getId(), null);
    }

    @Test
    void requestReset_mailFailureDoesNotThrowAndTokenStaysSaved() {
        User known = user("stored@example.com");
        when(userEmailLookup.findForSignIn(EMAIL)).thenReturn(Optional.of(known));
        when(emailTemplateService.buildPasswordResetEmail(anyString(), anyString())).thenReturn("<html/>");
        doThrow(new RuntimeException("smtp down")).when(notificationGate)
                .sendEmail(any(), any(), anyString(), anyString(), anyString());

        assertThatCode(() -> service.requestReset(EMAIL)).doesNotThrowAnyException();

        verify(tokenRepository).save(any(PasswordResetToken.class));
    }

    // ---- resetPassword: token state ----

    @Test
    void resetPassword_unknownTokenIs400AndChangesNothing() {
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.resetPassword(TOKEN, STRONG_PASSWORD))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Invalid or expired reset token");
                });

        assertNoResetSideEffects();
    }

    @Test
    void resetPassword_usedTokenIs400AndChangesNothing() {
        PasswordResetToken used = token(UUID.randomUUID(), Instant.now().plus(Duration.ofMinutes(30)),
                Instant.now().minusSeconds(10));
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(used));

        assertThatThrownBy(() -> service.resetPassword(TOKEN, STRONG_PASSWORD))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Reset token has already been used");
                });

        assertNoResetSideEffects();
    }

    @Test
    void resetPassword_expiredTokenIs400AndChangesNothing() {
        PasswordResetToken expired = token(UUID.randomUUID(), Instant.now().minus(Duration.ofMinutes(5)), null);
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.resetPassword(TOKEN, STRONG_PASSWORD))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Reset token has expired");
                });

        assertNoResetSideEffects();
    }

    @Test
    void resetPassword_deletedAccountIs400AndChangesNothing() {
        User deleted = user("deleted@example.com");
        deleted.setDeletedAt(Instant.now().minusSeconds(60));
        PasswordResetToken valid = token(deleted.getId(), Instant.now().plus(Duration.ofMinutes(30)), null);
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(valid));
        when(userRepository.findAndLockById(deleted.getId())).thenReturn(Optional.of(deleted));

        assertThatThrownBy(() -> service.resetPassword(TOKEN, STRONG_PASSWORD))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Invalid or expired reset token");
                });

        assertThat(deleted.getPassword()).isEqualTo("old-hash");
        verify(userRepository, never()).save(any());
        verifyNoInteractions(passwordEncoder, refreshTokenRepository, auditService, loginAttemptService);
        verify(tokenRepository, never()).save(any());
        assertThat(valid.getUsedAt()).isNull();
    }

    // ---- resetPassword: strength rules ----

    private void assertWeak(String password, String message) {
        PasswordResetToken valid = token(UUID.randomUUID(), Instant.now().plus(Duration.ofMinutes(30)), null);
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(valid));

        assertThatThrownBy(() -> service.resetPassword(TOKEN, password))
                .isInstanceOf(WeakPasswordException.class)
                .hasMessage(message);

        assertNoResetSideEffects();
        assertThat(valid.getUsedAt()).isNull();
    }

    @Test
    void resetPassword_tooShortPasswordIsRejected() {
        assertWeak("Ab1!xyz", "Password must be at least 8 characters long");
    }

    @Test
    void resetPassword_nullPasswordIsRejectedAsTooShort() {
        assertWeak(null, "Password must be at least 8 characters long");
    }

    @Test
    void resetPassword_noUppercaseIsRejected() {
        assertWeak("newpassw0rd!", "Password must contain at least one uppercase letter");
    }

    @Test
    void resetPassword_noLowercaseIsRejected() {
        assertWeak("NEWPASSW0RD!", "Password must contain at least one lowercase letter");
    }

    @Test
    void resetPassword_noDigitIsRejected() {
        assertWeak("NewPassword!", "Password must contain at least one digit");
    }

    @Test
    void resetPassword_noSpecialCharacterIsRejected() {
        assertWeak("NewPassw0rd1", "Password must contain at least one special character");
    }

    @Test
    void resetPassword_eightCharacterPasswordWithAllClassesIsAccepted() {
        User known = user("stored@example.com");
        PasswordResetToken valid = token(known.getId(), Instant.now().plus(Duration.ofMinutes(30)), null);
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(valid));
        when(userRepository.findAndLockById(known.getId())).thenReturn(Optional.of(known));
        when(passwordEncoder.encode("Abcdef1!")).thenReturn("new-hash");

        service.resetPassword(TOKEN, "Abcdef1!");

        assertThat(known.getPassword()).isEqualTo("new-hash");
    }

    // ---- resetPassword: success ----

    @Test
    void resetPassword_successSavesPasswordRevokesSessionsMarksTokenUsedAndAudits() {
        User known = user("stored@example.com");
        PasswordResetToken valid = token(known.getId(), Instant.now().plus(Duration.ofMinutes(30)), null);
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(valid));
        when(userRepository.findAndLockById(known.getId())).thenReturn(Optional.of(known));
        when(passwordEncoder.encode(STRONG_PASSWORD)).thenReturn("new-hash");

        Instant before = Instant.now();
        service.resetPassword(TOKEN, STRONG_PASSWORD);
        Instant after = Instant.now();

        assertThat(known.getPassword()).isEqualTo("new-hash");
        verify(userRepository).save(known);
        verify(refreshTokenRepository).deleteAllByUserId(known.getId());
        assertThat(valid.getUsedAt()).isBetween(before, after);
        verify(tokenRepository).save(valid);
        verify(auditService).logInCurrentTransaction(known.getId(), "PASSWORD_RESET_COMPLETED", "USER",
                known.getId(), null);
        // The audit of the reset must join the reset's own transaction, not a separate one.
        verify(auditService, never()).log(any(), anyString(), anyString(), any(), any());
    }

    @Test
    void resetPassword_successClearsLoginLockoutWhenNoTransactionIsActive() {
        // AfterCommit runs the action at once without an active transaction (documented on
        // AfterCommit), so this unit test can observe it without a transaction manager.
        User known = user("stored@example.com");
        PasswordResetToken valid = token(known.getId(), Instant.now().plus(Duration.ofMinutes(30)), null);
        when(tokenRepository.findAndLockByToken(TOKEN)).thenReturn(Optional.of(valid));
        when(userRepository.findAndLockById(known.getId())).thenReturn(Optional.of(known));
        when(passwordEncoder.encode(STRONG_PASSWORD)).thenReturn("new-hash");

        service.resetPassword(TOKEN, STRONG_PASSWORD);

        verify(loginAttemptService).resetAttempts("stored@example.com");
    }
}
