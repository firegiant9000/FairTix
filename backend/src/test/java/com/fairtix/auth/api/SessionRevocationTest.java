package com.fairtix.auth.api;

import com.fairtix.auth.WithMockPrincipal;
import com.fairtix.auth.application.JwtService;
import com.fairtix.auth.domain.PasswordResetToken;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.auth.infrastructure.RefreshTokenRepository;
import com.fairtix.users.domain.Role;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A password reset or an account deletion ends every session the account had: the refresh
 * tokens issued before it no longer refresh.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Transactional
class SessionRevocationTest {

  private static final String SPA = "http://localhost:3000";

  @Autowired private WebApplicationContext context;
  @Autowired private JwtService jwtService;
  @Autowired private UserRepository userRepository;
  @Autowired private PasswordResetTokenRepository resetTokenRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private RefreshTokenRepository refreshTokenRepository;

  private MockMvc mockMvc;
  private User user;
  private User admin;

  @BeforeEach
  void setUp() {
    mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    user = saveUser("revoke-user@test.com", Role.USER);
    admin = saveUser("revoke-admin@test.com", Role.ADMIN);
  }

  @Test
  void passwordReset_revokesEveryRefreshTokenOfTheAccount() throws Exception {
    String laptop = jwtService.generateRefreshToken(user.getId());
    String phone = jwtService.generateRefreshToken(user.getId());

    resetPassword(user);

    refresh(laptop).andExpect(status().isUnauthorized());
    refresh(phone).andExpect(status().isUnauthorized());
  }

  @Test
  void passwordReset_leavesOtherAccountsSignedIn() throws Exception {
    String othersSession = jwtService.generateRefreshToken(admin.getId());

    resetPassword(user);

    refresh(othersSession).andExpect(status().isOk());
  }

  @Test
  void selfDeletion_revokesRefreshTokens() throws Exception {
    String session = flushedSession(user);

    mockMvc.perform(delete("/api/users/me")
            .with(WithMockPrincipal.user(user.getId(), user.getEmail())))
        .andExpect(status().isNoContent());

    // Refresh refuses a deleted account anyway; check the rows went too.
    assertEquals(0, tokensOf(user));
    refresh(session).andExpect(status().isUnauthorized());
  }

  @Test
  void adminDeletion_revokesTheTargetsRefreshTokens() throws Exception {
    String session = flushedSession(user);

    mockMvc.perform(delete("/api/admin/users/" + user.getId())
            .with(WithMockPrincipal.admin(admin.getId(), admin.getEmail())))
        .andExpect(status().isNoContent());

    assertEquals(0, tokensOf(user));
    refresh(session).andExpect(status().isUnauthorized());
  }

  /** A token that outlived its account some other way (a row deleted by hand, older code). */
  @Test
  void refresh_forADeletedAccount_isRejected() throws Exception {
    String session = jwtService.generateRefreshToken(user.getId());
    user.setDeletedAt(Instant.now());
    userRepository.saveAndFlush(user);

    refresh(session).andExpect(status().isUnauthorized());
  }

  /** A session whose row is in the database, so the JDBC count below can see it go. */
  private String flushedSession(User u) {
    String session = jwtService.generateRefreshToken(u.getId());
    refreshTokenRepository.flush();
    assertEquals(1, tokensOf(u));
    return session;
  }

  private int tokensOf(User u) {
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ?", Integer.class, u.getId());
    return count == null ? 0 : count;
  }

  private ResultActions refresh(String rawRefreshToken) throws Exception {
    return mockMvc.perform(post("/auth/refresh")
        .header("Origin", SPA)
        .cookie(new Cookie("fairtix_refresh", rawRefreshToken)));
  }

  private void resetPassword(User target) throws Exception {
    PasswordResetToken token = new PasswordResetToken();
    token.setUserId(target.getId());
    token.setToken(UUID.randomUUID().toString());
    token.setExpiresAt(Instant.now().plus(1, ChronoUnit.HOURS));
    resetTokenRepository.save(token);

    mockMvc.perform(post("/auth/reset-password")
            .header("Origin", SPA)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"token\":\"" + token.getToken() + "\",\"newPassword\":\"N3w-Passw0rd!\"}"))
        .andExpect(status().isNoContent());
  }

  private User saveUser(String email, Role role) {
    User u = new User();
    u.setEmail(email);
    u.setPassword(passwordEncoder.encode("Test1234!"));
    u.setRole(role);
    return userRepository.save(u);
  }
}
