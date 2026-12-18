package com.fairtix.inventory.application;

import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.dto.SeatPositionUpdate;
import com.fairtix.inventory.infrastructure.SeatRepository;

import jakarta.persistence.EntityNotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SeatServiceTest {

    @Mock SeatRepository seatRepository;
    @Mock EventRepository eventRepository;

    @InjectMocks SeatService service;

    private UUID eventId;
    private Event event;

    @BeforeEach
    void setUp() {
        eventId = UUID.randomUUID();
        event = mock(Event.class);
    }

    @Test
    void createSeat_rejects_unknown_event() {
        when(eventRepository.findById(eventId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createSeat(eventId, "VIP", "A", "1", BigDecimal.TEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(eventId.toString());

        verify(seatRepository, never()).save(any());
    }

    @Test
    void createSeat_rejects_existing_seat() {
        when(eventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(seatRepository.existsByEvent_IdAndSectionAndRowLabelAndSeatNumber(eventId, "VIP", "A", "1"))
                .thenReturn(true);

        assertThatThrownBy(() -> service.createSeat(eventId, "VIP", "A", "1", BigDecimal.TEN))
                .isInstanceOf(DuplicateSeatException.class);

        verify(seatRepository, never()).save(any());
    }

    @Test
    void createSeat_maps_unique_constraint_race_to_duplicate() {
        when(eventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(seatRepository.existsByEvent_IdAndSectionAndRowLabelAndSeatNumber(eventId, "VIP", "A", "1"))
                .thenReturn(false);
        when(seatRepository.save(any(Seat.class))).thenThrow(new DataIntegrityViolationException("unique"));

        assertThatThrownBy(() -> service.createSeat(eventId, "VIP", "A", "1", BigDecimal.TEN))
                .isInstanceOf(DuplicateSeatException.class);
    }

    @Test
    void createSeat_returns_saved_seat() {
        when(eventRepository.findById(eventId)).thenReturn(Optional.of(event));
        when(seatRepository.existsByEvent_IdAndSectionAndRowLabelAndSeatNumber(eventId, "VIP", "A", "1"))
                .thenReturn(false);
        when(seatRepository.save(any(Seat.class))).thenAnswer(inv -> inv.getArgument(0));

        Seat result = service.createSeat(eventId, "VIP", "A", "1", BigDecimal.TEN);

        assertThat(result.getEvent()).isSameAs(event);
        assertThat(result.getSection()).isEqualTo("VIP");
        assertThat(result.getRowLabel()).isEqualTo("A");
        assertThat(result.getSeatNumber()).isEqualTo("1");
        assertThat(result.getPrice()).isEqualByComparingTo(BigDecimal.TEN);
        verify(seatRepository).save(result);
    }

    @Test
    void bulkUpdatePositions_applies_and_saves() {
        UUID seatId = UUID.randomUUID();
        when(event.getId()).thenReturn(eventId);
        Seat seat = new Seat(event, "VIP", "A", "1", BigDecimal.TEN);
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));

        service.bulkUpdatePositions(eventId,
                List.of(new SeatPositionUpdate(seatId, 1.5, 2.5, 90.0)), UUID.randomUUID());

        assertThat(seat.getPosX()).isEqualTo(1.5);
        assertThat(seat.getPosY()).isEqualTo(2.5);
        assertThat(seat.getRotation()).isEqualTo(90.0);
        verify(seatRepository).save(seat);
    }

    @Test
    void bulkUpdatePositions_rejects_seat_of_another_event() {
        UUID seatId = UUID.randomUUID();
        when(event.getId()).thenReturn(UUID.randomUUID());
        Seat seat = new Seat(event, "VIP", "A", "1", BigDecimal.TEN);
        when(seatRepository.findById(seatId)).thenReturn(Optional.of(seat));

        assertThatThrownBy(() -> service.bulkUpdatePositions(eventId,
                List.of(new SeatPositionUpdate(seatId, 1.5, 2.5, 90.0)), UUID.randomUUID()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(seatId.toString());

        assertThat(seat.getPosX()).isNull();
        assertThat(seat.getPosY()).isNull();
        assertThat(seat.getRotation()).isNull();
        verify(seatRepository, never()).save(any());
    }

    @Test
    void bulkUpdatePositions_throws_for_unknown_seat() {
        UUID seatId = UUID.randomUUID();
        when(seatRepository.findById(seatId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.bulkUpdatePositions(eventId,
                List.of(new SeatPositionUpdate(seatId, 1.0, 2.0, null)), UUID.randomUUID()))
                .isInstanceOf(EntityNotFoundException.class)
                .hasMessageContaining(seatId.toString());

        verify(seatRepository, never()).save(any());
    }
}
