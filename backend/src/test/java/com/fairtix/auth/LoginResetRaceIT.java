package com.fairtix.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * A login whose password check passed must not leave a session behind a password reset that
 * races it. Login issues its refresh token under a share lock on the user row, after checking
 * the password hash it verified is still the stored one; a reset locks that row before it
 * deletes the account's refresh tokens. Each test is red without the share lock.
 */
class LoginResetRaceIT extends PostgresIT {

  private static final String SPA = "http://localhost:3000";
  private static final String OLD_PASSWORD = "0ld-Passw0rd!";

  @Autowired private WebApplicationContext context;
  @Autowired private DataSource dataSource;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private UserRepository userRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private PasswordResetTokenRepository resetTokenRepository;

  /**
   * The reset has changed the password and deleted the tokens, not yet committed. Login reads
   * the committed (old) hash, so its password check passes; it then waits on the reset's row
   * lock, sees the new hash, and is refused.
   */
  @Test
  void loginDuringAnUncommittedReset_waitsAndIsRejected() throws Exception {
    User user = saveUser();
    MockMvc mockMvc = mockMvc();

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

      Future<MvcResult> login = pool.submit(() -> login(mockMvc, user));

      assertThat(awaitLockWaiter("for share"))
          .as("login waits on the reset's user-row lock").isTrue();
      reset.commit();
      assertThat(login.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(401);
    } finally {
      pool.shutdownNow();
    }

    assertThat(tokensOf(user)).isZero();
  }

  /**
   * Login runs first and is held before its commit: a third connection holds a SHARE lock on
   * refresh_tokens, so login (holding the user-row share lock) waits on its token INSERT. The
   * reset then has to wait for the login, and its delete takes the login's token too. Without
   * the share lock the reset's UPDATE doesn't wait for the login at all.
   */
  @Test
  void resetDuringAnUncommittedLogin_deletesTheTokenThatLoginIssued() throws Exception {
    User user = saveUser();
    String resetToken = saveResetToken(user);
    MockMvc mockMvc = mockMvc();

    ExecutorService pool = Executors.newFixedThreadPool(2);
    try (Connection blocker = dataSource.getConnection()) {
      blocker.setAutoCommit(false);
      try (PreparedStatement ps = blocker.prepareStatement(
          "LOCK TABLE refresh_tokens IN SHARE MODE")) {
        ps.execute();
      }

      Future<MvcResult> login = pool.submit(() -> login(mockMvc, user));
      assertThat(awaitLockWaiter("insert into refresh_tokens"))
          .as("login is held at its token INSERT").isTrue();

      Future<?> reset = pool.submit(() -> passwordResetService.resetPassword(resetToken, "N3w-Passw0rd!"));
      // The reset row-locks the user when it reads it (#388), so it waits at that SELECT.
      assertThat(awaitLockWaiter("from users"))
          .as("reset waits on the login's share lock").isTrue();

      blocker.rollback();
      assertThat(login.get(30, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
      reset.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }

    assertThat(tokensOf(user)).as("no session survives the reset").isZero();
  }

  private MockMvc mockMvc() {
    return MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  private MvcResult login(MockMvc mockMvc, User user) throws Exception {
    return mockMvc.perform(post("/auth/login")
            .header("Origin", SPA)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"" + user.getEmail() + "\",\"password\":\"" + OLD_PASSWORD + "\"}"))
        .andReturn();
  }

  private int tokensOf(User user) {
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ?", Integer.class, user.getId());
    return count == null ? 0 : count;
  }

  private User saveUser() {
    User user = new User();
    user.setEmail("login_race_" + UUID.randomUUID() + "@test.com");
    user.setPassword(passwordEncoder.encode(OLD_PASSWORD));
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
