package com.fairtix.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.fairtix.auth.application.PasswordResetService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.support.PostgresIT;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import java.sql.Connection;
import java.sql.PreparedStatement;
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
 * A reset token is single-use even when two resets present it at once. The second reset must
 * wait for the first and then be refused, not overwrite the password the first one set.
 * Red without the token-row lock in {@code PasswordResetService.resetPassword}.
 */
class ResetTokenRaceIT extends PostgresIT {

  private static final String FIRST_HASH = "$2a$10$firstresetwinsfirstresetwins";

  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private UserRepository userRepository;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private PasswordResetTokenRepository resetTokenRepository;

  /**
   * The first reset is held before its commit (a raw connection has marked the token used and
   * set the password). The real reset with the same token then waits on the token row and,
   * once the first commits, answers 400 and leaves the first password in place.
   */
  @Test
  void secondResetWithTheSameToken_waitsAndIsRefused() throws Exception {
    User user = saveUser();
    String resetToken = saveResetToken(user);

    ExecutorService pool = Executors.newSingleThreadExecutor();
    Future<?> second;
    try (Connection first = dataSource.getConnection()) {
      first.setAutoCommit(false);
      try (PreparedStatement ps = first.prepareStatement(
          "UPDATE password_reset_tokens SET used_at = now() WHERE token = ?")) {
        ps.setString(1, resetToken);
        ps.executeUpdate();
      }
      try (PreparedStatement ps = first.prepareStatement(
          "UPDATE users SET password = ? WHERE id = ?")) {
        ps.setString(1, FIRST_HASH);
        ps.setObject(2, user.getId());
        ps.executeUpdate();
      }

      second = pool.submit(() -> passwordResetService.resetPassword(resetToken, "S3cond-Passw0rd!"));

      // Any lock: unfixed, the second reset waits on the user row instead, then overwrites.
      assertThat(awaitLockWaiter("")).as("the second reset waits for the first").isTrue();
      first.commit();

      Throwable thrown = catchThrowable(() -> second.get(30, TimeUnit.SECONDS));
      assertThat(thrown).isInstanceOf(ExecutionException.class);
      assertThat(thrown.getCause()).isInstanceOfSatisfying(ResponseStatusException.class,
          ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    } finally {
      pool.shutdownNow();
    }

    assertThat(jdbcTemplate.queryForObject(
        "SELECT password FROM users WHERE id = ?", String.class, user.getId()))
        .as("the first reset's password stands").isEqualTo(FIRST_HASH);
  }

  private User saveUser() {
    User user = new User();
    user.setEmail("reset_race_" + UUID.randomUUID() + "@test.com");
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
