package com.fairtix.auth;

import com.fairtix.notifications.application.NotificationGate;
import com.fairtix.support.PostgresIT;
import com.fairtix.users.application.UserService;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Registration on PostgreSQL commits the new user before it writes the verification
 * token or sends the email, and never needs a second pooled connection.
 *
 * <p>Red on commit {@code 36d0c23}: the token was inserted in a {@code REQUIRES_NEW}
 * transaction while the user row was still uncommitted in the outer one, so the
 * {@code email_verification_tokens.user_id} foreign key rejected it. The failure was
 * swallowed, and no user ever got a verification email from sign-up. H2 hid this.
 */
// The spy bean makes its own context: close it after the class so its pool doesn't
// count against the shared container's max_connections for the rest of the suite.
@DirtiesContext
class RegistrationFlowIT extends PostgresIT {

  @Autowired private WebApplicationContext context;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @MockitoSpyBean private NotificationGate notificationGate;
  @Autowired private UserService userService;

  private MockMvc mockMvc;

  @BeforeEach
  void setUp() {
    mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
  }

  private int register(String email) throws Exception {
    return mockMvc.perform(post("/auth/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"%s\",\"password\":\"Password123!\"}".formatted(email)))
        .andReturn().getResponse().getStatus();
  }

  private int tokensFor(String email) {
    return jdbc.queryForObject("""
        SELECT count(*) FROM email_verification_tokens t
        JOIN users u ON u.id = t.user_id WHERE u.email = ?""", Integer.class, email);
  }

  @Test
  void register_createsVerificationToken() throws Exception {
    String email = "reg-" + UUID.randomUUID() + "@test.com";

    assertThat(register(email)).isEqualTo(200);

    assertThat(tokensFor(email)).isEqualTo(1);
  }

  @Test
  void register_holdsOneConnection() throws Exception {
    var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
    List<Integer> activeAtSend = new CopyOnWriteArrayList<>();
    List<Boolean> txAtSend = new CopyOnWriteArrayList<>();
    doAnswer(inv -> {
      activeAtSend.add(pool.getActiveConnections());
      txAtSend.add(TransactionSynchronizationManager.isActualTransactionActive());
      return inv.callRealMethod();
    }).when(notificationGate).sendEmail(any(), any(), anyString(), anyString(), anyString());

    assertThat(register("pool-" + UUID.randomUUID() + "@test.com")).isEqualTo(200);

    // Open-in-view keeps the request's first connection; the send must not add one.
    assertThat(activeAtSend).hasSize(1);
    assertThat(activeAtSend.get(0)).isLessThanOrEqualTo(1);
    assertThat(txAtSend).containsExactly(false);
  }

  /**
   * The new session commits with the user, so a deletion that lands while the verification
   * email is being sent revokes it. Red when the refresh token was issued after the send:
   * it outlived the deleted account.
   */
  @Test
  void deletionDuringTheSend_leavesNoSession() throws Exception {
    String email = "del-" + UUID.randomUUID() + "@test.com";
    AtomicReference<UUID> deleted = new AtomicReference<>();
    doAnswer(inv -> {
      UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email);
      userService.deleteAccount(userId);
      deleted.set(userId);
      return inv.callRealMethod();
    }).when(notificationGate).sendEmail(any(), any(), anyString(), anyString(), anyString());

    assertThat(register(email)).isEqualTo(200);

    assertThat(deleted.get()).as("the account was deleted during the send").isNotNull();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?",
        Integer.class, deleted.get())).isZero();
  }

  /** The deployed setting behind {@link #concurrentSameEmail_one409}'s log check. */
  @Test
  void mainFile_hidesServerErrorDetail() throws Exception {
    var props = new java.util.Properties();
    try (var reader = java.nio.file.Files.newBufferedReader(
        java.nio.file.Path.of("src/main/resources/application.properties"))) {
      props.load(reader);
    }
    assertThat(props.getProperty("spring.datasource.hikari.data-source-properties.logServerErrorDetail"))
        .isEqualTo("false");
  }

  /**
   * The loser gets 409, and the error log doesn't carry the address (PostgreSQL's
   * {@code Key (email)=(…)} detail). The log check is a guard, not a reliable red: the
   * race may also end at the pre-insert lookup, which logs nothing.
   */
  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void concurrentSameEmail_one409(CapturedOutput output) throws Exception {
    String email = "race-" + UUID.randomUUID() + "@test.com";
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<Integer>> results = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        results.add(pool.submit(() -> {
          start.await();
          return register(email);
        }));
      }
      start.countDown();
      List<Integer> statuses = new ArrayList<>();
      for (Future<Integer> r : results) {
        statuses.add(r.get(60, TimeUnit.SECONDS));
      }
      assertThat(statuses).containsExactlyInAnyOrder(200, 409);
      assertThat(tokensFor(email)).isEqualTo(1);
      assertThat(output.getAll()).doesNotContain(email);
    } finally {
      pool.shutdownNow();
    }
  }
}
