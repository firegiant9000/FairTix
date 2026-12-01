package com.fairtix.auth.api;

import com.fairtix.audit.infrastructure.AuditLogRepository;
import com.fairtix.auth.application.LoginAttemptService;
import com.fairtix.auth.application.PasswordResetService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.users.application.UserService;
import com.fairtix.users.domain.Role;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A password reset and an account deletion lock the user row, so they must finish on the one
 * connection they hold: the audit row is written in their transaction, and the reset clears
 * the Redis login lockout only after it commits. The pool tests hold every connection but
 * one; an audit that asks for a second (REQUIRES_NEW) waits out the Hikari timeout and fails.
 *
 * <p>Same {@code @SpringBootTest} configuration as {@link FailedLoginPoolTest}, so the two
 * share one context and one pool.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = "spring.datasource.hikari.connection-timeout=3000")
class ResetAndDeleteConnectionTest {

  private static final String NEW_PASSWORD = "N3w-Passw0rd!";

  @Autowired private PasswordResetService passwordResetService;
  @Autowired private UserService userService;
  @Autowired private LoginAttemptService loginAttemptService;
  @Autowired private PasswordResetTokenRepository resetTokenRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private AuditLogRepository auditLogRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private DataSource dataSource;

  @Test
  void passwordReset_auditsOnItsOwnConnection() throws Exception {
    User user = saveUser(Role.USER);
    String token = saveResetToken(user);

    withOneFreeConnection(() -> passwordResetService.resetPassword(token, NEW_PASSWORD));

    // The reset swallowed a failed audit before, so check the row, not just the outcome.
    assertThat(auditRows("PASSWORD_RESET_COMPLETED", user.getId(), user.getId())).isEqualTo(1);
  }

  @Test
  void selfDeletion_auditsOnItsOwnConnection() throws Exception {
    User user = saveUser(Role.USER);

    withOneFreeConnection(() -> userService.deleteAccount(user.getId()));

    assertThat(auditRows("USER_DELETED", user.getId(), user.getId())).isEqualTo(1);
  }

  @Test
  void adminDeletion_auditsOnItsOwnConnection() throws Exception {
    User admin = saveUser(Role.ADMIN);
    User target = saveUser(Role.USER);

    withOneFreeConnection(() -> userService.adminDeleteAccount(admin.getId(), target.getId()));

    assertThat(auditRows("ADMIN_USER_DELETED", admin.getId(), target.getId())).isEqualTo(1);
  }

  @Test
  void passwordReset_clearsTheLoginLockoutOnlyAfterCommit() {
    User user = saveUser(Role.USER);
    String token = saveResetToken(user);
    lockOut(user.getEmail());

    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
      passwordResetService.resetPassword(token, NEW_PASSWORD);
      assertThat(loginAttemptService.isLocked(user.getEmail()))
          .as("lockout cleared before the reset committed").isTrue();
    });

    assertThat(loginAttemptService.isLocked(user.getEmail())).isFalse();
  }

  @Test
  void rolledBackPasswordReset_keepsTheLoginLockout() {
    User user = saveUser(Role.USER);
    String token = saveResetToken(user);
    lockOut(user.getEmail());

    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
      passwordResetService.resetPassword(token, NEW_PASSWORD);
      status.setRollbackOnly();
    });

    assertThat(loginAttemptService.isLocked(user.getEmail())).isTrue();
    loginAttemptService.resetAttempts(user.getEmail());
  }

  private void withOneFreeConnection(Runnable action) throws SQLException {
    int poolSize = dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize();
    List<Connection> held = new ArrayList<>();
    try {
      for (int i = 0; i < poolSize - 1; i++) {
        held.add(dataSource.getConnection());
      }
      action.run();
    } finally {
      for (Connection connection : held) {
        connection.close();
      }
    }
  }

  private void lockOut(String email) {
    for (int i = 0; i < loginAttemptService.getMaxAttempts(); i++) {
      loginAttemptService.recordFailure(email);
    }
    assertThat(loginAttemptService.isLocked(email)).isTrue();
  }

  private long auditRows(String action, UUID actorId, UUID resourceId) {
    return auditLogRepository.findAll().stream()
        .filter(a -> action.equals(a.getAction()))
        .filter(a -> actorId.equals(a.getUserId()))
        .filter(a -> resourceId.equals(a.getResourceId()))
        .count();
  }

  private String saveResetToken(User user) {
    PasswordResetToken token = new PasswordResetToken();
    token.setUserId(user.getId());
    token.setToken(UUID.randomUUID().toString());
    token.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
    resetTokenRepository.save(token);
    return token.getToken();
  }

  private User saveUser(Role role) {
    User u = new User();
    u.setEmail("conn-" + UUID.randomUUID() + "@test.com");
    u.setPassword(passwordEncoder.encode("Test1234!"));
    u.setRole(role);
    return userRepository.save(u);
  }
}
