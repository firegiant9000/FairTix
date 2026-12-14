package com.fairtix.analytics.application;

import com.fairtix.analytics.api.AnalyticsResponse;
import com.fairtix.analytics.api.AnalyticsResponse.DailyHoldCount;
import com.fairtix.analytics.api.AnalyticsResponse.DailyRevenue;
import com.fairtix.analytics.api.AnalyticsResponse.EventInventory;
import com.fairtix.analytics.api.AnalyticsResponse.VenueCount;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.inventory.domain.HoldStatus;
import com.fairtix.inventory.domain.SeatStatus;
import com.fairtix.inventory.infrastructure.SeatHoldRepository;
import com.fairtix.inventory.infrastructure.SeatRepository;
import com.fairtix.orders.infrastructure.OrderRepository;
import com.fairtix.refunds.infrastructure.RefundRepository;
import com.fairtix.tickets.infrastructure.TicketRepository;
import com.fairtix.users.infrastructure.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AnalyticsServiceTest {

  @Mock private EventRepository eventRepository;
  @Mock private SeatRepository seatRepository;
  @Mock private SeatHoldRepository seatHoldRepository;
  @Mock private UserRepository userRepository;
  @Mock private OrderRepository orderRepository;
  @Mock private TicketRepository ticketRepository;
  @Mock private RefundRepository refundRepository;

  private AnalyticsService service;

  @BeforeEach
  void setUp() {
    service = new AnalyticsService(eventRepository, seatRepository, seatHoldRepository,
        userRepository, orderRepository, ticketRepository, refundRepository);
  }

  private static Object[] row(Object... cols) {
    return cols;
  }

  private static List<Object[]> rows(Object[]... rows) {
    return new ArrayList<>(List.of(rows));
  }

  private void stubHolds(long active, long confirmed, long expired, long released) {
    when(seatHoldRepository.countByStatusGrouped()).thenReturn(rows(
        row(HoldStatus.ACTIVE, active),
        row(HoldStatus.CONFIRMED, confirmed),
        row(HoldStatus.EXPIRED, expired),
        row(HoldStatus.RELEASED, released)));
  }

  // ---------------------------------------------------------------------------
  // Zero-filled status maps
  // ---------------------------------------------------------------------------

  @Test
  void emptyRepositoriesYieldEveryStatusAtZero() {
    AnalyticsResponse response = service.getDashboardAnalytics();

    assertThat(response.seatsByStatus().keySet())
        .containsExactly("AVAILABLE", "HELD", "BOOKED", "SOLD");
    assertThat(response.seatsByStatus().values()).containsOnly(0L);
    assertThat(response.holdsByStatus().keySet())
        .containsExactly("ACTIVE", "CONFIRMED", "EXPIRED", "RELEASED");
    assertThat(response.holdsByStatus().values()).containsOnly(0L);
    assertThat(response.holdConfirmationRate()).isEqualTo(0.0);
    assertThat(response.topEventsByBookings()).isEmpty();
    assertThat(response.eventsByVenue()).isEmpty();
  }

  @Test
  void statusRowsOverrideZeroAndMissingStatusesStayZero() {
    when(seatRepository.countByStatusGrouped()).thenReturn(rows(
        row(SeatStatus.BOOKED, 7L),
        row(SeatStatus.AVAILABLE, 40L)));
    when(seatHoldRepository.countByStatusGrouped()).thenReturn(rows(
        row(HoldStatus.EXPIRED, 5L)));

    AnalyticsResponse response = service.getDashboardAnalytics();

    assertThat(response.seatsByStatus())
        .containsEntry("AVAILABLE", 40L)
        .containsEntry("HELD", 0L)
        .containsEntry("BOOKED", 7L)
        .containsEntry("SOLD", 0L);
    assertThat(response.holdsByStatus())
        .containsEntry("ACTIVE", 0L)
        .containsEntry("CONFIRMED", 0L)
        .containsEntry("EXPIRED", 5L)
        .containsEntry("RELEASED", 0L);
  }

  // ---------------------------------------------------------------------------
  // Overview
  // ---------------------------------------------------------------------------

  @Test
  void overviewTakesSeatBreakdownFromSeatMapAndTotalsFromRepositories() {
    when(eventRepository.count()).thenReturn(9L);
    when(eventRepository.countByStartTimeAfter(any(Instant.class))).thenReturn(4L);
    when(userRepository.count()).thenReturn(123L);
    when(seatRepository.count()).thenReturn(500L);
    when(seatRepository.countByStatusGrouped()).thenReturn(rows(
        row(SeatStatus.AVAILABLE, 300L),
        row(SeatStatus.HELD, 11L),
        row(SeatStatus.BOOKED, 22L),
        row(SeatStatus.SOLD, 33L)));

    AnalyticsResponse.OverviewStats overview = service.getDashboardAnalytics().overview();

    assertThat(overview.totalEvents()).isEqualTo(9L);
    assertThat(overview.upcomingEvents()).isEqualTo(4L);
    assertThat(overview.totalUsers()).isEqualTo(123L);
    assertThat(overview.totalSeats()).isEqualTo(500L);
    assertThat(overview.bookedSeats()).isEqualTo(22L);
    assertThat(overview.activeHolds()).isEqualTo(11L);
    assertThat(overview.soldSeats()).isEqualTo(33L);
  }

  // ---------------------------------------------------------------------------
  // Hold confirmation rate
  // ---------------------------------------------------------------------------

  @Test
  void confirmationRateRoundsDownToOneDecimal() {
    // 1 / 3 = 33.333...% -> 33.3
    stubHolds(0, 1, 1, 1);

    assertThat(service.getDashboardAnalytics().holdConfirmationRate()).isEqualTo(33.3);
  }

  @Test
  void confirmationRateRoundsUpToOneDecimal() {
    // 2 / 3 = 66.666...% -> 66.7
    stubHolds(0, 2, 1, 0);

    assertThat(service.getDashboardAnalytics().holdConfirmationRate()).isEqualTo(66.7);
  }

  @Test
  void confirmationRateIgnoresActiveHolds() {
    // 3 / (3 + 1 + 0) = 75.0; the 1000 ACTIVE holds must not dilute it
    stubHolds(1000, 3, 1, 0);

    assertThat(service.getDashboardAnalytics().holdConfirmationRate()).isEqualTo(75.0);
  }

  @Test
  void confirmationRateCountsExpiredAndReleasedAsCompleted() {
    // 1 / (1 + 2 + 5) = 12.5
    stubHolds(0, 1, 2, 5);

    assertThat(service.getDashboardAnalytics().holdConfirmationRate()).isEqualTo(12.5);
  }

  @Test
  void confirmationRateIsZeroWhenNoHoldCompleted() {
    stubHolds(8, 0, 0, 0);

    assertThat(service.getDashboardAnalytics().holdConfirmationRate()).isEqualTo(0.0);
  }

  @Test
  void confirmationRateIsHundredWhenAllCompletedHoldsConfirmed() {
    stubHolds(0, 4, 0, 0);

    assertThat(service.getDashboardAnalytics().holdConfirmationRate()).isEqualTo(100.0);
  }

  // ---------------------------------------------------------------------------
  // Top events by bookings
  // ---------------------------------------------------------------------------

  @Test
  void topEventsAreSortedByBookedDescendingAndLimitedToTen() {
    // 12 events with distinct booked counts 1..12, supplied in scrambled order
    int[] bookedCounts = {5, 12, 1, 9, 3, 11, 7, 2, 10, 6, 4, 8};
    List<Object[]> seatRows = new ArrayList<>();
    for (int booked : bookedCounts) {
      UUID id = new UUID(0L, booked);
      seatRows.add(row(id, "Event " + booked, SeatStatus.BOOKED, (long) booked));
    }
    when(seatRepository.countByEventAndStatus()).thenReturn(seatRows);

    List<EventInventory> top = service.getDashboardAnalytics().topEventsByBookings();

    assertThat(top).hasSize(10);
    assertThat(top).extracting(EventInventory::booked)
        .containsExactly(12L, 11L, 10L, 9L, 8L, 7L, 6L, 5L, 4L, 3L);
    assertThat(top).extracting(EventInventory::eventTitle)
        .startsWith("Event 12", "Event 11")
        .endsWith("Event 4", "Event 3");
    assertThat(top).extracting(EventInventory::eventId)
        .doesNotContain(new UUID(0L, 1), new UUID(0L, 2));
  }

  @Test
  void topEventsGroupStatusRowsPerEventAndMissingStatusesCountZero() {
    UUID popular = UUID.randomUUID();
    UUID quiet = UUID.randomUUID();
    when(seatRepository.countByEventAndStatus()).thenReturn(rows(
        row(quiet, "Quiet Night", SeatStatus.BOOKED, 2L),
        row(popular, "Big Show", SeatStatus.AVAILABLE, 100L),
        row(popular, "Big Show", SeatStatus.HELD, 6L),
        row(popular, "Big Show", SeatStatus.BOOKED, 30L),
        row(popular, "Big Show", SeatStatus.SOLD, 14L)));

    List<EventInventory> top = service.getDashboardAnalytics().topEventsByBookings();

    assertThat(top).containsExactly(
        new EventInventory(popular, "Big Show", 100L, 6L, 30L, 14L),
        new EventInventory(quiet, "Quiet Night", 0L, 0L, 2L, 0L));
  }

  // ---------------------------------------------------------------------------
  // Events by venue
  // ---------------------------------------------------------------------------

  @Test
  void eventsByVenueAreSortedByCountDescending() {
    when(eventRepository.countByVenueGrouped()).thenReturn(rows(
        row("Small Hall", 2L),
        row("Arena", 9L),
        row("Garden", 5L)));

    List<VenueCount> venues = service.getDashboardAnalytics().eventsByVenue();

    assertThat(venues).containsExactly(
        new VenueCount("Arena", 9L),
        new VenueCount("Garden", 5L),
        new VenueCount("Small Hall", 2L));
  }

  // ---------------------------------------------------------------------------
  // Per-day rows and other mappings
  // ---------------------------------------------------------------------------

  @Test
  void perDayRowsMapToDateStringAndCountOrAmount() {
    when(seatHoldRepository.countHoldsPerDay(any(Instant.class))).thenReturn(rows(
        row("2026-03-24", 3L),
        row("2026-03-25", 4)));
    when(orderRepository.revenuePerDay(any(Instant.class))).thenReturn(rows(
        row("2026-03-24", new BigDecimal("1250.00")),
        row("2026-03-25", new BigDecimal("75.50"))));
    when(ticketRepository.soldPerDay(any(Instant.class))).thenReturn(rows(
        row("2026-03-25", 12L)));
    when(refundRepository.requestedPerDay(any(Instant.class))).thenReturn(rows(
        row("2026-03-26", 1L)));
    when(orderRepository.totalRevenue()).thenReturn(new BigDecimal("1325.50"));

    AnalyticsResponse response = service.getDashboardAnalytics();

    assertThat(response.holdsPerDay()).containsExactly(
        new DailyHoldCount("2026-03-24", 3L),
        new DailyHoldCount("2026-03-25", 4L));
    assertThat(response.revenuePerDay()).extracting(DailyRevenue::date)
        .containsExactly("2026-03-24", "2026-03-25");
    assertThat(response.revenuePerDay()).extracting(DailyRevenue::amount)
        .usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
        .containsExactly(new BigDecimal("1250.00"), new BigDecimal("75.50"));
    assertThat(response.ticketsSoldPerDay())
        .containsExactly(new DailyHoldCount("2026-03-25", 12L));
    assertThat(response.refundsPerDay())
        .containsExactly(new DailyHoldCount("2026-03-26", 1L));
    assertThat(response.totalRevenue()).isEqualByComparingTo("1325.50");
  }

  @Test
  void usersByRoleMapsRoleNameToCount() {
    when(userRepository.countByRoleGrouped()).thenReturn(rows(
        row("ADMIN", 2L),
        row("USER", 40L)));

    assertThat(service.getDashboardAnalytics().usersByRole())
        .containsEntry("ADMIN", 2L)
        .containsEntry("USER", 40L)
        .hasSize(2);
  }
}
