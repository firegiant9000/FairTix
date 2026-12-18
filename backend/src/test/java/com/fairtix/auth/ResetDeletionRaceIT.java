package com.fairtix.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fairtix.auth.application.PasswordResetService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.support.PostgresIT;
import com.fairtix.users.application.UserService;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * A password reset must never bring a deleted account back (#388). Before the fix the reset
 * read the user without a lock and wrote the whole stale row back after a deletion committed
 * (original email, {@code deleted_at = NULL}), and a token issued before the deletion still
 * set a password on the deleted account.
 */
class ResetDeletionRaceIT extends PostgresIT {

  private static final String NEW_PASSWORD = "N3w-Passw0rd!";

  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private UserRepository userRepository;
  @Autowired private UserService userService;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private PasswordResetTokenRepository resetTokenRepository;

  /**
   * A raw connection anonymises the user row and holds the commit. The real reset waits on
   * the user row and, once the deletion commits, answers 400 and leaves the row deleted.
   * The raw deletion leaves the token in place, so the reset gets past the token checks and
   * only the user-row lock and the deleted check stop it.
   */
  @Test
  void resetWaitingOnADeletion_isRefusedOnceItCommits() throws Exception {
    User user = saveUser();
    String resetToken = saveResetToken(user);
    String anonymised = "deleted_" + user.getId() + "@fairtix.local";

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try (Connection deletion = dataSource.getConnection()) {
      deletion.setAutoCommit(false);
      try (PreparedStatement ps = deletion.prepareStatement(
          "UPDATE users SET email = ?, password = 'DELETED', deleted_at = now() WHERE id = ?")) {
        ps.setString(1, anonymised);
        ps.setObject(2, user.getId());
        ps.executeUpdate();
      }

      Future<?> reset = pool.submit(() -> passwordResetService.resetPassword(resetToken, NEW_PASSWORD));

      assertThat(awaitLockWaiter("users")).as("the reset waits for the deletion").isTrue();
      deletion.commit();

      assertBadRequest(reset);
    } finally {
      pool.shutdownNow();
    }

    assertStillDeleted(user, anonymised);
  }

  /** A token issued before the deletion is gone with it, and the reset is refused. */
  @Test
  void tokenIssuedBeforeDeletion_cannotSetAPassword() {
    User user = saveUser();
    String resetToken = saveResetToken(user);

    userService.deleteAccount(user.getId());

    assertThat(jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM password_reset_tokens WHERE user_id = ?", Integer.class, user.getId()))
        .as("deletion removes the reset tokens").isZero();
    Throwable thrown = catchThrowable(() -> passwordResetService.resetPassword(resetToken, NEW_PASSWORD));
    assertThat(thrown).isInstanceOfSatisfying(ResponseStatusException.class,
        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    assertStillDeleted(user, "deleted_" + user.getId() + "@fairtix.local");
  }

  /**
   * Lock order: a reset locks the token row, then the user row. A deletion must take them in
   * the same order, or a reset and a deletion of one account deadlock. A raw connection holds
   * the token row as an in-flight reset would; the deletion must wait on it while the user
   * row is still free.
   */
  @Test
  void deletion_waitsOnAnInFlightResetsTokenBeforeTouchingTheUserRow() throws Exception {
    User user = saveUser();
    String resetToken = saveResetToken(user);

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try (Connection reset = dataSource.getConnection()) {
      reset.setAutoCommit(false);
      try (PreparedStatement ps = reset.prepareStatement(
          "SELECT id FROM password_reset_tokens WHERE token = ? FOR UPDATE")) {
        ps.setString(1, resetToken);
        ps.executeQuery().close();
      }

      Future<?> deletion = pool.submit(() -> userService.deleteAccount(user.getId()));

      assertThat(awaitLockWaiter("password_reset_tokens"))
          .as("the deletion waits on the reset's token row").isTrue();
      try (PreparedStatement ps = reset.prepareStatement(
          "SELECT id FROM users WHERE id = ? FOR UPDATE NOWAIT")) {
        ps.setObject(1, user.getId());
        try (ResultSet rs = ps.executeQuery()) {
          assertThat(rs.next()).as("the user row is not yet locked by the deletion").isTrue();
        }
      }
      reset.commit();

      deletion.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    assertStillDeleted(user, "deleted_" + user.getId() + "@fairtix.local");
  }

  private void assertBadRequest(Future<?> future) {
    Throwable thrown = catchThrowable(() -> future.get(30, TimeUnit.SECONDS));
    assertThat(thrown).isInstanceOf(ExecutionException.class);
    assertThat(thrown.getCause()).isInstanceOfSatisfying(ResponseStatusException.class,
        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
  }

  private void assertStillDeleted(User user, String anonymisedEmail) {
    var row = jdbcTemplate.queryForMap(
        "SELECT email, password, deleted_at FROM users WHERE id = ?", user.getId());
    assertThat(row.get("deleted_at")).as("deleted_at").isNotNull();
    assertThat(row.get("email")).as("email").isEqualTo(anonymisedEmail);
    assertThat(row.get("password")).as("password").isEqualTo("DELETED");
  }

  private User saveUser() {
    User user = new User();
    user.setEmail("reset_delete_" + UUID.randomUUID() + "@test.com");
    user.setPassword("$2a$10$dummyhashfortest");
    return userRepository.save(user);
  }

  private String saveResetToken(User user) {
    PasswordResetToken token = new PasswordResetToken();
    token.setUserId(user.getId());
    token.setToken(UUID.randomUUID().toString());
    token.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
    return resetTokenRepository.save(token).getToken();
  }

  /** Waits until a backend running a statement containing {@code sqlFragment} is blocked on a lock. */
  private boolean awaitLockWaiter(String sqlFragment) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    while (System.nanoTime() < deadline) {
      Integer count = jdbcTemplate.queryForObject(
          "SELECT COUNT(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock'"
              + " AND datname = current_database() AND query ILIKE '%' || ? || '%'",
          Integer.class, sqlFragment);
      if (count != null && count >= 1) {
        return true;
      }
      Thread.sleep(50);
    }
    return false;
  }
}
