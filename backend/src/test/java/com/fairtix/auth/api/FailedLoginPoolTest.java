package com.fairtix.auth.api;

import com.fairtix.audit.domain.AuditLog;
import com.fairtix.audit.infrastructure.AuditLogRepository;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.ArrayList;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Concurrent failed logins can't starve the connection pool. Each one writes a
 * {@code LOGIN_FAILED} audit row (REQUIRES_NEW), and anyone can trigger it
 * without signing in, so it must not need a second connection while holding one.
 *
 * <p>Red on commit {@code 89da4c9}: {@code AuthController.login} was
 * {@code @Transactional}, so each failed login held its connection while the
 * audit write waited for another. With more concurrent failures than the pool
 * (4 in tests), every request stalled until the Hikari timeout and returned 500.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
    properties = "spring.datasource.hikari.connection-timeout=3000")
class FailedLoginPoolTest {

  private static final int CONCURRENT = 12; // 3x the test pool of 4
  private static final String GOOD_PASSWORD = "G00d-Passw0rd!";

  @Autowired private WebApplicationContext context;
  @Autowired private AuditLogRepository auditLogRepository;
  @Autowired private UserRepository userRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private DataSource dataSource;

  @Test
  void concurrentFailedLogins_allReturn401() throws Exception {
    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
        .apply(springSecurity())
        .build();
    Instant testStart = Instant.now();
    ExecutorService pool = Executors.newFixedThreadPool(CONCURRENT);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < CONCURRENT; i++) {
        String email = "nobody-" + UUID.randomUUID() + "@test.com";
        results.add(pool.submit(() -> {
          start.await();
          return mockMvc.perform(post("/auth/login")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{ \"email\": \"%s\", \"password\": \"Wrong-P4ss!\" }".formatted(email)))
              .andReturn().getResponse().getStatus();
        }));
      }
      start.countDown();

      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> result : results) {
        statuses.add(result.get(60, TimeUnit.SECONDS));
      }
      assertThat(statuses).containsOnly(401);

      // A 401 alone could hide a swallowed audit failure: every row must be written.
      List<AuditLog> rows = auditLogRepository.findAll().stream()
          .filter(a -> "LOGIN_FAILED".equals(a.getAction()))
          .filter(a -> a.getUserId() == null)
          .filter(a -> !a.getCreatedAt().isBefore(testStart))
          .toList();
      assertThat(rows).hasSize(CONCURRENT);
    } finally {
      pool.shutdownNow();
    }
  }

  /**
   * A successful login needs one connection, not two. Its refresh token is issued in a
   * transaction whose connection open-in-view keeps until the request ends, so the
   * {@code USER_LOGIN} audit must use that connection. With the test holding all but one of
   * the pool's connections, a login that asks for a second one times out and fails.
   */
  @Test
  void successfulLogin_needsOnlyOneConnection() throws Exception {
    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
        .apply(springSecurity())
        .build();
    User user = new User();
    user.setEmail("pool-ok-" + UUID.randomUUID() + "@test.com");
    user.setPassword(passwordEncoder.encode(GOOD_PASSWORD));
    userRepository.save(user);

    int poolSize = dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize();
    List<Connection> held = new ArrayList<>();
    int status;
    try {
      for (int i = 0; i < poolSize - 1; i++) {
        held.add(dataSource.getConnection());
      }
      status = mockMvc.perform(post("/auth/login")
              .contentType(MediaType.APPLICATION_JSON)
              .content("{ \"email\": \"%s\", \"password\": \"%s\" }"
                  .formatted(user.getEmail(), GOOD_PASSWORD)))
          .andReturn().getResponse().getStatus();
    } finally {
      for (Connection connection : held) {
        connection.close();
      }
    }

    assertThat(status).isEqualTo(200);
    assertThat(auditLogRepository.findAll().stream()
        .filter(a -> "USER_LOGIN".equals(a.getAction()))
        .filter(a -> user.getId().equals(a.getUserId())))
        .hasSize(1);
  }
}
