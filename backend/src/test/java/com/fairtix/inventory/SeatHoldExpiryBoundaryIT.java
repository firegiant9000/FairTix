package com.fairtix.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.inventory.application.SeatHoldService;
import com.fairtix.inventory.domain.HoldStatus;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.domain.SeatHold;
import com.fairtix.inventory.infrastructure.SeatHoldRepository;
import com.fairtix.inventory.infrastructure.SeatRepository;
import com.fairtix.support.PostgresIT;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Seat hold expiry at the exact boundary. The sweep and extension updates in
 * {@link SeatHoldRepository} compare {@code expires_at} with a strict {@code <}, so a
 * hold whose {@code expiresAt} equals the cutoff is not yet expired: it stays in its
 * status, the seat keeps its status, and the owner keeps the hold. One microsecond
 * later (PostgreSQL's timestamp precision) it is expired.
 *
 * <p>The cutoff is passed to the repository, so time is controlled without a clock.
 * {@code SeatHoldService.confirmHold} reads {@code Instant.now()} and is not covered.
 * Not {@code @Transactional}: every write commits, and {@link PostgresIT} truncates the
 * tables after each test. State is asserted by querying the database.
 */
class SeatHoldExpiryBoundaryIT extends PostgresIT {

  private static final Duration TICK = Duration.of(1, ChronoUnit.MICROS);

  @Autowired private UserRepository userRepository;
  @Autowired private EventRepository eventRepository;
  @Autowired private SeatRepository seatRepository;
  @Autowired private SeatHoldService seatHoldService;
  @Autowired private SeatHoldRepository seatHoldRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private PlatformTransactionManager transactionManager;

  private Seat seat;
  private User buyer;
  private Event event;
  private Instant expiresAt;

  @BeforeEach
  void setUp() {
    event = eventRepository.save(
        new Event("Boundary Concert", null, Instant.now().plusSeconds(86400), (UUID) null));
    seat = seatRepository.save(new Seat(event, "A", "1", "1", new BigDecimal("50.00")));
    buyer = newUser("buyer@test.com");
    expiresAt = Instant.now().plus(Duration.ofHours(1)).truncatedTo(ChronoUnit.MICROS);
  }

  @Test
  void activeHold_atCutoffMinusOneMicro_isNotExpired() {
    SeatHold hold = activeHold();
    String seatBefore = seatStatus();

    assertThat(expireActive(hold, expiresAt.minus(TICK))).isZero();

    assertUnchanged(hold, "ACTIVE", seatBefore);
  }

  @Test
  void activeHold_atExactCutoff_isNotExpired() {
    SeatHold hold = activeHold();
    String seatBefore = seatStatus();

    assertThat(expireActive(hold, expiresAt)).isZero();

    assertUnchanged(hold, "ACTIVE", seatBefore);
  }

  @Test
  void activeHold_atCutoffPlusOneMicro_isExpired() {
    SeatHold hold = activeHold();

    assertThat(expireActive(hold, expiresAt.plus(TICK))).isEqualTo(1);

    assertThat(holdStatus(hold)).isEqualTo("EXPIRED");
    assertThat(holdOwner(hold)).isEqualTo(buyer.getId());
  }

  @Test
  void confirmedHold_atCutoffMinusOneMicro_isNotEnded() {
    SeatHold hold = confirmedHold();
    String seatBefore = seatStatus();

    assertThat(endConfirmed(hold, HoldStatus.EXPIRED, expiresAt.minus(TICK))).isZero();

    assertUnchanged(hold, "CONFIRMED", seatBefore);
  }

  @Test
  void confirmedHold_atExactCutoff_isNotEnded() {
    SeatHold hold = confirmedHold();
    String seatBefore = seatStatus();

    assertThat(endConfirmed(hold, HoldStatus.EXPIRED, expiresAt)).isZero();

    assertUnchanged(hold, "CONFIRMED", seatBefore);
    assertThat(seatBefore).isEqualTo("BOOKED");
  }

  @Test
  void confirmedHold_atCutoffPlusOneMicro_isEnded() {
    SeatHold hold = confirmedHold();

    assertThat(endConfirmed(hold, HoldStatus.EXPIRED, expiresAt.plus(TICK))).isEqualTo(1);

    assertThat(holdStatus(hold)).isEqualTo("EXPIRED");
    assertThat(holdOwner(hold)).isEqualTo(buyer.getId());
  }

  @Test
  void confirmedHold_atCutoffPlusOneMicro_canBeReleasedInstead() {
    SeatHold hold = confirmedHold();

    assertThat(endConfirmed(hold, HoldStatus.RELEASED, expiresAt.plus(TICK))).isEqualTo(1);

    assertThat(holdStatus(hold)).isEqualTo("RELEASED");
  }

  @Test
  void extendExpiry_toExactCurrentExpiry_changesNothing() {
    SeatHold hold = confirmedHold();

    assertThat(extend(hold, HoldStatus.CONFIRMED, expiresAt)).isZero();

    assertThat(storedExpiresAt(hold)).isEqualTo(expiresAt);
    assertThat(holdStatus(hold)).isEqualTo("CONFIRMED");
  }

  @Test
  void extendExpiry_toOneMicroPastCurrentExpiry_extends() {
    SeatHold hold = confirmedHold();
    Instant extendTo = expiresAt.plus(TICK);

    assertThat(extend(hold, HoldStatus.CONFIRMED, extendTo)).isEqualTo(1);

    assertThat(storedExpiresAt(hold)).isEqualTo(extendTo);
    assertThat(holdStatus(hold)).isEqualTo("CONFIRMED");
    assertThat(holdOwner(hold)).isEqualTo(buyer.getId());
  }

  // ---- helpers ----

  private int expireActive(SeatHold hold, Instant now) {
    return inTransaction(() -> seatHoldRepository.expireActiveHoldIfStillExpired(hold.getId(), now));
  }

  private int endConfirmed(SeatHold hold, HoldStatus newStatus, Instant cutoff) {
    return inTransaction(
        () -> seatHoldRepository.endConfirmedHoldIfStillExpired(hold.getId(), newStatus, cutoff));
  }

  private int extend(SeatHold hold, HoldStatus status, Instant extendTo) {
    return inTransaction(
        () -> seatHoldRepository.extendExpiry(List.of(hold.getId()), status, extendTo));
  }

  private int inTransaction(java.util.function.Supplier<Integer> work) {
    Integer rows = new TransactionTemplate(transactionManager).execute(status -> work.get());
    return rows == null ? 0 : rows;
  }

  private void assertUnchanged(SeatHold hold, String expectedHoldStatus, String expectedSeatStatus) {
    assertThat(holdStatus(hold)).isEqualTo(expectedHoldStatus);
    assertThat(seatStatus()).isEqualTo(expectedSeatStatus);
    assertThat(holdOwner(hold)).isEqualTo(buyer.getId());
    assertThat(storedExpiresAt(hold)).isEqualTo(expiresAt);
  }

  private SeatHold activeHold() {
    SeatHold hold = seatHoldService.createHold(event.getId(), List.of(seat.getId()), buyer.getId(), 10)
        .get(0);
    jdbcTemplate.update("UPDATE seat_holds SET expires_at = ? WHERE id = ?",
        Timestamp.from(expiresAt), hold.getId());
    return hold;
  }

  private SeatHold confirmedHold() {
    SeatHold hold = activeHold();
    seatHoldService.confirmHold(hold.getId(), buyer.getId());
    return hold;
  }

  private String holdStatus(SeatHold hold) {
    return jdbcTemplate.queryForObject("SELECT status FROM seat_holds WHERE id = ?", String.class, hold.getId());
  }

  private UUID holdOwner(SeatHold hold) {
    return jdbcTemplate.queryForObject("SELECT owner_id FROM seat_holds WHERE id = ?", UUID.class, hold.getId());
  }

  private Instant storedExpiresAt(SeatHold hold) {
    return jdbcTemplate.queryForObject("SELECT expires_at FROM seat_holds WHERE id = ?", Timestamp.class,
        hold.getId()).toInstant();
  }

  private String seatStatus() {
    return jdbcTemplate.queryForObject("SELECT status FROM seats WHERE id = ?", String.class, seat.getId());
  }

  private User newUser(String email) {
    User user = new User();
    user.setEmail(email);
    user.setPassword("$2a$10$dummyhashfortest");
    user.setEmailVerified(true);
    return userRepository.save(user);
  }
}
