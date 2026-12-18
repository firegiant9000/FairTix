package com.fairtix.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fairtix.auth.application.JwtService;
import com.fairtix.auth.application.PasswordResetService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.support.PostgresIT;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import jakarta.servlet.http.Cookie;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * A refresh in flight while the account's password is reset must not leave a session behind.
 * {@code /auth/refresh} share-locks the user row; a reset locks that row before it deletes
 * the account's refresh tokens. Each test is red without the share lock.
 */
class SessionRevocationRaceIT extends PostgresIT {

  private static final String SPA = "http://localhost:3000";

  @Autowired private WebApplicationContext context;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private UserRepository userRepository;
  @Autowired private JwtService jwtService;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private PasswordResetTokenRepository resetTokenRepository;

  /** The reset has updated the user and deleted the tokens, not yet committed: refresh waits, then 401. */
  @Test
  void refreshDuringAnUncommittedReset_waitsAndIsRejected() throws Exception {
    User user = saveUser();
    String session = jwtService.generateRefreshToken(user.getId());
    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

    ExecutorService pool = Executors.newSingleThreadExecutor();
    try (Connection reset = dataSource.getConnection()) {
      reset.setAutoCommit(false);
      try (PreparedStatement ps = reset.prepareStatement(
          "UPDATE users SET password = 'reset' WHERE id = ?")) {
        ps.setObject(1, user.getId());
        ps.executeUpdate();
      }
      try (PreparedStatement ps = reset.prepareStatement(
          "DELETE FROM refresh_tokens WHERE user_id = ?")) {
        ps.setObject(1, user.getId());
        ps.executeUpdate();
      }

      Future<MvcResult> refresh = pool.submit(() -> mockMvc.perform(post("/auth/refresh")
              .header("Origin", SPA)
              .cookie(new Cookie("fairtix_refresh", session)))
          .andReturn());

      assertThat(awaitLockWaiter("for share"))
          .as("refresh waits on the reset's user-row lock").isTrue();
      reset.commit();
      assertThat(refresh.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(401);
    } finally {
      pool.shutdownNow();
    }

    assertThat(tokensOf(user)).isZero();
  }

  /**
   * The real refresh runs first and is held just before its commit: a third connection locks the
   * old token row, so the refresh (holding the user-row share lock, its new token inserted) waits
   * on its rotation UPDATE. The reset then has to wait for the refresh, and its delete takes the
   * new token too. Without the share lock the reset's delete runs first and misses the new token.
   */
  @Test
  void resetDuringAnUncommittedRefresh_deletesTheTokenThatRefreshIssued() throws Exception {
    User user = saveUser();
    String session = jwtService.generateRefreshToken(user.getId());
    String resetToken = saveResetToken(user);
    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (PreparedStatement ps = blocker.prepareStatement(
          "SELECT id FROM refresh_tokens WHERE user_id = ? FOR UPDATE")) {
        ps.setObject(1, user.getId());
        ps.executeQuery().close();
      }

      Future<MvcResult> refresh = pool.submit(() -> mockMvc.perform(post("/auth/refresh")
              .header("Origin", SPA)
              .cookie(new Cookie("fairtix_refresh", session)))
          .andReturn());
      assertThat(awaitLockWaiter("update refresh_tokens"))
          .as("refresh is held at its rotation UPDATE").isTrue();

      Future<?> reset = pool.submit(() -> passwordResetService.resetPassword(resetToken, "N3w-Passw0rd!"));
      // The reset row-locks the user when it reads it (#388), so it waits at that SELECT.
      assertThat(awaitLockWaiter("from users"))
          .as("reset waits on the refresh's share lock").isTrue();

      blocker.rollback();
      assertThat(refresh.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
      reset.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    assertThat(tokensOf(user)).as("no session survives the reset").isZero();
  }

  private int tokensOf(User user) {
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ?", Integer.class, user.getId());
    return count == null ? 0 : count;
  }

  private User saveUser() {
    User user = new User();
    user.setEmail("revoke_race_" + UUID.randomUUID() + "@test.com");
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
