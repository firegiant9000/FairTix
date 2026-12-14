package com.fairtix.holds.application;

import com.fairtix.holds.dto.InventoryStatsResponse;
import com.fairtix.holds.infrastructure.EventHoldRepository;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.domain.SeatStatus;
import com.fairtix.inventory.infrastructure.SeatRepository;
import com.fairtix.tickets.domain.TicketKind;
import com.fairtix.tickets.infrastructure.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class InventoryStatsServiceTest {

  private SeatRepository seats;
  private TicketRepository tickets;
  private EventHoldRepository holds;
  private InventoryStatsService service;

  private UUID eventId;

  @BeforeEach
  void setUp() {
    seats = mock(SeatRepository.class);
    tickets = mock(TicketRepository.class);
    holds = mock(EventHoldRepository.class);
    service = new InventoryStatsService(seats, tickets, holds);
    eventId = UUID.randomUUID();
  }

  private static List<Seat> seatsWith(int available, int held, int booked) {
    List<Seat> list = new ArrayList<>();
    int n = 0;
    for (int i = 0; i < available; i++) list.add(seat(n++, SeatStatus.AVAILABLE));
    for (int i = 0; i < held; i++) list.add(seat(n++, SeatStatus.HELD));
    for (int i = 0; i < booked; i++) list.add(seat(n++, SeatStatus.BOOKED));
    return list;
  }

  private static Seat seat(int n, SeatStatus status) {
    Seat s = new Seat(null, "A", "1", String.valueOf(n), BigDecimal.TEN);
    s.setStatus(status);
    return s;
  }

  private void stubCounts(long paid, long comp, long activeHolds) {
    when(tickets.countByEvent_IdAndKind(eventId, TicketKind.PAID)).thenReturn(paid);
    when(tickets.countByEvent_IdAndKind(eventId, TicketKind.COMP)).thenReturn(comp);
    when(holds.countActiveByEvent(eventId)).thenReturn(activeHolds);
  }

  @Test
  void statsFor_splitsCapacitySoldCompedHeldAndAvailable() {
    when(seats.findByEvent_Id(eventId)).thenReturn(seatsWith(4, 5, 3));
    stubCounts(2, 1, 3);

    InventoryStatsResponse stats = service.statsFor(eventId);

    assertThat(stats.eventId()).isEqualTo(eventId);
    assertThat(stats.capacity()).isEqualTo(12);
    assertThat(stats.sold()).isEqualTo(2);
    assertThat(stats.comped()).isEqualTo(1);
    assertThat(stats.held()).isEqualTo(3);
    assertThat(stats.available()).isEqualTo(4);
  }

  @Test
  void statsFor_cartHeldIsHeldSeatsMinusActiveHolds() {
    when(seats.findByEvent_Id(eventId)).thenReturn(seatsWith(0, 7, 0));
    stubCounts(0, 0, 3);

    InventoryStatsResponse stats = service.statsFor(eventId);

    assertThat(stats.cartHeld()).isEqualTo(4);
    assertThat(stats.held()).isEqualTo(3);
  }

  @Test
  void statsFor_cartHeldClampedToZeroWhenActiveHoldsExceedHeldSeats() {
    when(seats.findByEvent_Id(eventId)).thenReturn(seatsWith(0, 2, 0));
    stubCounts(0, 0, 5);

    InventoryStatsResponse stats = service.statsFor(eventId);

    assertThat(stats.cartHeld()).isZero();
    assertThat(stats.held()).isEqualTo(5);
  }

  @Test
  void statsFor_eventWithNoSeatsReturnsAllZeros() {
    when(seats.findByEvent_Id(eventId)).thenReturn(List.of());
    stubCounts(0, 0, 0);

    InventoryStatsResponse stats = service.statsFor(eventId);

    assertThat(stats).isEqualTo(new InventoryStatsResponse(eventId, 0, 0, 0, 0, 0, 0));
  }
}
