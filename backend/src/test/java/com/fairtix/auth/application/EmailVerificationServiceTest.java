package com.fairtix.auth.application;

import com.fairtix.auth.domain.EmailVerificationToken;
import com.fairtix.auth.infrastructure.EmailVerificationTokenRepository;
import com.fairtix.notifications.application.EmailTemplateService;
import com.fairtix.notifications.application.NotificationGate;
import com.fairtix.notifications.domain.NotificationCategory;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link EmailVerificationService}. The service's constants are private, so the
 * source values are used here: MAX_ACTIVE_TOKENS = 3, TOKEN_EXPIRY_HOURS = 24 and
 * RESEND_COOLDOWN = 60 seconds.
 */
class EmailVerificationServiceTest {

  private static final int MAX_ACTIVE_TOKENS = 3;
  private static final long TOKEN_EXPIRY_HOURS = 24;
  private static final String BASE_URL = "https://app.example.com";

  private EmailVerificationTokenRepository tokenRepository;
  private UserRepository userRepository;
  private NotificationGate notificationGate;
  private EmailTemplateService emailTemplateService;
  private PlatformTransactionManager transactionManager;
  private EmailVerificationService service;

  @BeforeEach
  void setUp() {
    tokenRepository = mock(EmailVerificationTokenRepository.class);
    userRepository = mock(UserRepository.class);
    notificationGate = mock(NotificationGate.class);
    emailTemplateService = mock(EmailTemplateService.class);
    transactionManager = mock(PlatformTransactionManager.class);
    when(transactionManager.getTransaction(any(TransactionDefinition.class)))
        .thenReturn(new SimpleTransactionStatus());
    service = new EmailVerificationService(
        tokenRepository, userRepository, notificationGate, emailTemplateService,
        BASE_URL, transactionManager);
  }

  // -- helpers --------------------------------------------------------------

  private static EmailVerificationToken token(UUID userId, String value, Instant createdAt) {
    EmailVerificationToken t = new EmailVerificationToken();
    t.setUserId(userId);
    t.setToken(value);
    t.setExpiresAt(Instant.now().plus(Duration.ofHours(TOKEN_EXPIRY_HOURS)));
    ReflectionTestUtils.setField(t, "createdAt", createdAt);
    return t;
  }

  private static User user(UUID id) {
    User u = new User();
    u.setId(id);
    u.setEmail("person@example.com");
    return u;
  }

  private List<EmailVerificationToken> existingTokens(UUID userId, int count) {
    List<EmailVerificationToken> list = new ArrayList<>();
    Instant oldest = Instant.now().minus(Duration.ofHours(count));
    for (int i = 0; i < count; i++) {
      list.add(token(userId, "existing-token-" + i, oldest.plus(Duration.ofHours(i))));
    }
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(list);
    return list;
  }

  // -- verifyToken: failures ------------------------------------------------

  @Test
  void verifyToken_unknownToken_throws400_andChangesNothing() {
    when(tokenRepository.findByToken("unknown-token")).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.verifyToken("unknown-token"))
        .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
          assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ex.getReason()).isEqualTo("Invalid verification token");
        });

    verifyNoInteractions(userRepository);
    verify(tokenRepository, never()).save(any());
  }

  @Test
  void verifyToken_usedToken_throws400_andChangesNothing() {
    UUID userId = UUID.randomUUID();
    Instant usedAt = Instant.now().minusSeconds(300);
    EmailVerificationToken used = token(userId, "used-token", Instant.now().minusSeconds(600));
    used.setUsedAt(usedAt);
    when(tokenRepository.findByToken("used-token")).thenReturn(Optional.of(used));

    assertThatThrownBy(() -> service.verifyToken("used-token"))
        .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
          assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ex.getReason()).isEqualTo("Verification token already used");
        });

    assertThat(used.getUsedAt()).isEqualTo(usedAt);
    verifyNoInteractions(userRepository);
    verify(tokenRepository, never()).save(any());
  }

  @Test
  void verifyToken_usedAndExpiredToken_reportsAlreadyUsed() {
    UUID userId = UUID.randomUUID();
    EmailVerificationToken both = token(userId, "both-token", Instant.now().minusSeconds(900));
    both.setExpiresAt(Instant.now().minusSeconds(60));
    both.setUsedAt(Instant.now().minusSeconds(300));
    when(tokenRepository.findByToken("both-token")).thenReturn(Optional.of(both));

    assertThatThrownBy(() -> service.verifyToken("both-token"))
        .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
          assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ex.getReason()).isEqualTo("Verification token already used");
        });

    verifyNoInteractions(userRepository);
    verify(tokenRepository, never()).save(any());
  }

  @Test
  void verifyToken_expiredToken_throws400_andChangesNothing() {
    UUID userId = UUID.randomUUID();
    EmailVerificationToken expired = token(userId, "expired-token", Instant.now().minusSeconds(600));
    expired.setExpiresAt(Instant.now().minusSeconds(60));
    when(tokenRepository.findByToken("expired-token")).thenReturn(Optional.of(expired));

    assertThatThrownBy(() -> service.verifyToken("expired-token"))
        .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
          assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
          assertThat(ex.getReason()).isEqualTo("Verification token has expired");
        });

    assertThat(expired.getUsedAt()).isNull();
    verifyNoInteractions(userRepository);
    verify(tokenRepository, never()).save(any());
  }

  @Test
  void verifyToken_missingUser_throws404_andDoesNotConsumeToken() {
    UUID userId = UUID.randomUUID();
    EmailVerificationToken valid = token(userId, "valid-token", Instant.now());
    when(tokenRepository.findByToken("valid-token")).thenReturn(Optional.of(valid));
    when(userRepository.findById(userId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.verifyToken("valid-token"))
        .isInstanceOfSatisfying(ResponseStatusException.class, ex -> {
          assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
          assertThat(ex.getReason()).isEqualTo("User not found");
        });

    assertThat(valid.getUsedAt()).isNull();
    verify(userRepository, never()).save(any());
    verify(tokenRepository, never()).save(any());
  }

  // -- verifyToken: success -------------------------------------------------

  @Test
  void verifyToken_validToken_marksUserVerified_andTokenUsed() {
    UUID userId = UUID.randomUUID();
    User user = user(userId);
    EmailVerificationToken valid = token(userId, "valid-token", Instant.now());
    when(tokenRepository.findByToken("valid-token")).thenReturn(Optional.of(valid));
    when(userRepository.findById(userId)).thenReturn(Optional.of(user));
    assertThat(user.isEmailVerified()).isFalse();

    Instant before = Instant.now();
    service.verifyToken("valid-token");
    Instant after = Instant.now();

    assertThat(user.isEmailVerified()).isTrue();
    assertThat(valid.getUsedAt()).isBetween(before, after);
    verify(userRepository).save(user);
    verify(tokenRepository).save(valid);
  }

  // -- sendVerificationEmail: token cap -------------------------------------

  @Test
  void sendVerificationEmail_atCap_deletesOldestUntilOneFewerRemains_thenSavesOne() {
    UUID userId = UUID.randomUUID();
    List<EmailVerificationToken> existing = existingTokens(userId, MAX_ACTIVE_TOKENS);
    EmailVerificationToken oldest = existing.get(0);

    service.sendVerificationEmail(user(userId));

    verify(tokenRepository, times(1)).delete(any(EmailVerificationToken.class));
    verify(tokenRepository).delete(oldest);
    assertThat(existing).hasSize(MAX_ACTIVE_TOKENS - 1);
    verify(tokenRepository, times(1)).save(any(EmailVerificationToken.class));
  }

  @Test
  void sendVerificationEmail_overCap_deletesOldestFirst_untilBelowCap() {
    UUID userId = UUID.randomUUID();
    List<EmailVerificationToken> existing = existingTokens(userId, MAX_ACTIVE_TOKENS + 2);
    List<EmailVerificationToken> snapshot = new ArrayList<>(existing);

    service.sendVerificationEmail(user(userId));

    InOrder order = inOrder(tokenRepository);
    order.verify(tokenRepository).delete(snapshot.get(0));
    order.verify(tokenRepository).delete(snapshot.get(1));
    order.verify(tokenRepository).delete(snapshot.get(2));
    order.verify(tokenRepository).save(any(EmailVerificationToken.class));
    verify(tokenRepository, times(3)).delete(any(EmailVerificationToken.class));
    assertThat(existing).containsExactly(snapshot.get(3), snapshot.get(4));
  }

  @Test
  void sendVerificationEmail_belowCap_deletesNothing() {
    UUID userId = UUID.randomUUID();
    existingTokens(userId, MAX_ACTIVE_TOKENS - 1);

    service.sendVerificationEmail(user(userId));

    verify(tokenRepository, never()).delete(any(EmailVerificationToken.class));
    verify(tokenRepository, times(1)).save(any(EmailVerificationToken.class));
  }

  // -- sendVerificationEmail: token and email -------------------------------

  @Test
  void sendVerificationEmail_savesTokenForUser_expiringInAbout24Hours() {
    UUID userId = UUID.randomUUID();
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(new ArrayList<>());

    Instant before = Instant.now();
    service.sendVerificationEmail(user(userId));
    Instant after = Instant.now();

    ArgumentCaptor<EmailVerificationToken> captor = ArgumentCaptor.forClass(EmailVerificationToken.class);
    verify(tokenRepository).save(captor.capture());
    EmailVerificationToken saved = captor.getValue();
    assertThat(saved.getUserId()).isEqualTo(userId);
    assertThat(saved.getToken()).isNotBlank();
    assertThat(saved.getUsedAt()).isNull();
    assertThat(saved.getExpiresAt()).isBetween(
        before.plus(Duration.ofHours(TOKEN_EXPIRY_HOURS)),
        after.plus(Duration.ofHours(TOKEN_EXPIRY_HOURS)));
  }

  @Test
  void sendVerificationEmail_sendsLinkWithSavedToken_throughGateAsAccountVerification() {
    UUID userId = UUID.randomUUID();
    User user = user(userId);
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(new ArrayList<>());
    when(emailTemplateService.buildVerificationEmail(any(), any())).thenReturn("<p>fake html</p>");

    service.sendVerificationEmail(user);

    ArgumentCaptor<EmailVerificationToken> captor = ArgumentCaptor.forClass(EmailVerificationToken.class);
    verify(tokenRepository).save(captor.capture());
    String expectedLink = BASE_URL + "/verify?token=" + captor.getValue().getToken();

    verify(emailTemplateService).buildVerificationEmail("person@example.com", expectedLink);
    verify(notificationGate).sendEmail(
        userId, NotificationCategory.ACCOUNT_VERIFICATION, "person@example.com",
        "Verify your FairTix account", "<p>fake html</p>");
    InOrder order = inOrder(transactionManager, notificationGate);
    order.verify(transactionManager).commit(any());
    order.verify(notificationGate).sendEmail(any(), any(), any(), any(), any());
  }

  @Test
  void sendVerificationEmail_whenSaveFails_rollsBack_andSendsNothing() {
    UUID userId = UUID.randomUUID();
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(new ArrayList<>());
    when(tokenRepository.save(any(EmailVerificationToken.class)))
        .thenThrow(new IllegalStateException("db down"));

    assertThatThrownBy(() -> service.sendVerificationEmail(user(userId)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("db down");

    verify(transactionManager).rollback(any());
    verify(transactionManager, never()).commit(any());
    verifyNoInteractions(notificationGate);
    verifyNoInteractions(emailTemplateService);
  }

  // -- resendAllowed --------------------------------------------------------

  @Test
  void resendAllowed_true_whenUserHasNoTokens() {
    UUID userId = UUID.randomUUID();
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(new ArrayList<>());

    assertThat(service.resendAllowed(userId)).isTrue();
  }

  @Test
  void resendAllowed_false_whenNewestTokenYoungerThanCooldown() {
    UUID userId = UUID.randomUUID();
    List<EmailVerificationToken> tokens = new ArrayList<>();
    tokens.add(token(userId, "old-token", Instant.now().minus(Duration.ofHours(1))));
    tokens.add(token(userId, "new-token", Instant.now().minusSeconds(10)));
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(tokens);

    assertThat(service.resendAllowed(userId)).isFalse();
  }

  @Test
  void resendAllowed_true_whenNewestTokenOlderThanCooldown() {
    UUID userId = UUID.randomUUID();
    List<EmailVerificationToken> tokens = new ArrayList<>();
    tokens.add(token(userId, "old-token", Instant.now().minus(Duration.ofHours(1))));
    tokens.add(token(userId, "new-token", Instant.now().minusSeconds(120)));
    when(tokenRepository.findByUserIdOrderByCreatedAtAsc(userId)).thenReturn(tokens);

    assertThat(service.resendAllowed(userId)).isTrue();
  }
}
