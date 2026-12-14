package com.fairtix.tickets.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.events.domain.Event;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.domain.SeatHold;
import com.fairtix.orders.domain.Order;
import com.fairtix.organizations.application.PlanEnforcementService;
import com.fairtix.tickets.domain.Ticket;
import com.fairtix.tickets.infrastructure.TicketRepository;
import com.fairtix.users.domain.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TicketServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID OTHER_USER_ID = UUID.randomUUID();
    private static final UUID ORDER_ID = UUID.randomUUID();
    private static final UUID TICKET_ID = UUID.randomUUID();
    private static final UUID ORG_ID = UUID.randomUUID();

    private TicketRepository ticketRepository;
    private AuditService auditService;
    private PlanEnforcementService planEnforcementService;
    private TicketService ticketService;

    private User user;
    private Order order;

    @BeforeEach
    void setUp() {
        ticketRepository = mock(TicketRepository.class);
        auditService = mock(AuditService.class);
        planEnforcementService = mock(PlanEnforcementService.class);
        ticketService = new TicketService(ticketRepository, auditService, planEnforcementService);

        user = mock(User.class);
        when(user.getId()).thenReturn(USER_ID);
        order = mock(Order.class);
        when(order.getUser()).thenReturn(user);
        when(order.getId()).thenReturn(ORDER_ID);
    }

    private SeatHold holdWithPrice(Event event, String price) {
        Seat seat = mock(Seat.class);
        when(seat.getEvent()).thenReturn(event);
        when(seat.getPrice()).thenReturn(new BigDecimal(price));
        SeatHold hold = mock(SeatHold.class);
        when(hold.getSeat()).thenReturn(seat);
        return hold;
    }

    private Ticket ticketOwnedBy(UUID ownerId) {
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(ownerId);
        Ticket ticket = mock(Ticket.class);
        when(ticket.getUser()).thenReturn(owner);
        return ticket;
    }

    @Test
    void issueTickets_noHolds_skipsPlanCheckAndAuditsZero() {
        ticketService.issueTickets(order, List.of());

        verifyNoInteractions(planEnforcementService);
        verify(auditService).logInCurrentTransaction(USER_ID, "TICKETS_ISSUED", "TICKET", ORDER_ID, "count=0");
    }

    @Test
    @SuppressWarnings("unchecked")
    void issueTickets_twoHolds_checksPlanSavesTicketsAtSeatPricesAndAudits() {
        Event event = mock(Event.class);
        when(event.getOrganizationId()).thenReturn(ORG_ID);
        SeatHold first = holdWithPrice(event, "25.00");
        SeatHold second = holdWithPrice(event, "40.50");

        ticketService.issueTickets(order, List.of(first, second));

        verify(planEnforcementService).checkCanIssueTicket(ORG_ID);
        ArgumentCaptor<List<Ticket>> captor = ArgumentCaptor.forClass(List.class);
        verify(ticketRepository).saveAll(captor.capture());
        List<Ticket> saved = captor.getValue();
        assertThat(saved).hasSize(2);
        assertThat(saved).extracting(Ticket::getPrice)
                .containsExactly(new BigDecimal("25.00"), new BigDecimal("40.50"));
        assertThat(saved).extracting(Ticket::getUser).containsOnly(user);
        assertThat(saved).extracting(Ticket::getOrder).containsOnly(order);
        assertThat(saved).extracting(Ticket::getEvent).containsOnly(event);
        verify(auditService).logInCurrentTransaction(USER_ID, "TICKETS_ISSUED", "TICKET", ORDER_ID, "count=2");
    }

    @Test
    void getTicket_owner_returnsTicket() {
        Ticket ticket = ticketOwnedBy(USER_ID);
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));

        assertThat(ticketService.getTicket(TICKET_ID, USER_ID)).isSameAs(ticket);
    }

    @Test
    void getTicket_otherUser_throwsNotFound() {
        Ticket ticket = ticketOwnedBy(OTHER_USER_ID);
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.of(ticket));

        assertThatThrownBy(() -> ticketService.getTicket(TICKET_ID, USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getTicket_unknownId_throwsNotFound() {
        when(ticketRepository.findById(TICKET_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ticketService.getTicket(TICKET_ID, USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getTicketForCalendar_owner_returnsTicket() {
        Ticket ticket = ticketOwnedBy(USER_ID);
        when(ticketRepository.findByIdWithEventAndVenue(TICKET_ID)).thenReturn(Optional.of(ticket));

        assertThat(ticketService.getTicketForCalendar(TICKET_ID, USER_ID)).isSameAs(ticket);
    }

    @Test
    void getTicketForCalendar_otherUser_throwsNotFound() {
        Ticket ticket = ticketOwnedBy(OTHER_USER_ID);
        when(ticketRepository.findByIdWithEventAndVenue(TICKET_ID)).thenReturn(Optional.of(ticket));

        assertThatThrownBy(() -> ticketService.getTicketForCalendar(TICKET_ID, USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getTicketForCalendar_unknownId_throwsNotFound() {
        when(ticketRepository.findByIdWithEventAndVenue(TICKET_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> ticketService.getTicketForCalendar(TICKET_ID, USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
