package com.fairtix.organizations.dashboard.application;

import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.organizations.dashboard.dto.OrganizerDashboardDtos.AttendeePage;
import com.fairtix.organizations.dashboard.dto.OrganizerDashboardDtos.AttendeeRow;
import com.fairtix.organizations.dashboard.dto.OrganizerDashboardDtos.EventFinancials;
import com.fairtix.organizations.dashboard.dto.OrganizerDashboardDtos.EventInventory;
import com.fairtix.organizations.dashboard.dto.OrganizerDashboardDtos.OrganizerEventSummary;
import com.fairtix.organizations.dashboard.infrastructure.DashboardQueryRepository;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.domain.Plan;
import com.fairtix.organizations.infrastructure.OrganizationRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrganizerDashboardServiceTest {

    @Mock DashboardQueryRepository queries;
    @Mock EventRepository events;
    @Mock OrganizationRepository organizations;

    @InjectMocks OrganizerDashboardService service;

    private UUID orgId;
    private UUID eventId;

    @BeforeEach
    void setUp() {
        orgId = UUID.randomUUID();
        eventId = UUID.randomUUID();
    }

    // -- helpers -----------------------------------------------------------

    private Event eventOwnedBy(UUID owner) {
        Event event = new Event("Test Show", null, Instant.parse("2030-01-01T20:00:00Z"), UUID.randomUUID());
        if (owner != null) {
            event.setOrganizationId(owner);
        }
        return event;
    }

    private void givenEventInOrg() {
        when(events.findById(eventId)).thenReturn(Optional.of(eventOwnedBy(orgId)));
    }

    private void givenOrgWithPlan(Plan plan) {
        Organization org = mock(Organization.class);
        when(org.getPlan()).thenReturn(plan);
        when(organizations.findById(orgId)).thenReturn(Optional.of(org));
    }

    private static Object[] seatRow(String status, Number count) {
        return new Object[] {status, count};
    }

    // -- organisation check ------------------------------------------------

    @Test
    void eventSummary_rejects_event_of_another_org() {
        when(events.findById(eventId)).thenReturn(Optional.of(eventOwnedBy(UUID.randomUUID())));

        assertThatThrownBy(() -> service.eventSummary(orgId, eventId))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(queries, organizations);
    }

    @Test
    void eventSummary_rejects_event_with_null_org() {
        when(events.findById(eventId)).thenReturn(Optional.of(eventOwnedBy(null)));

        assertThatThrownBy(() -> service.eventSummary(orgId, eventId))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(queries, organizations);
    }

    @Test
    void eventSummary_rejects_unknown_event() {
        when(events.findById(eventId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.eventSummary(orgId, eventId))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(queries, organizations);
    }

    @Test
    void velocity_rejects_event_of_another_org_or_null_org() {
        when(events.findById(eventId))
                .thenReturn(Optional.of(eventOwnedBy(UUID.randomUUID())))
                .thenReturn(Optional.of(eventOwnedBy(null)));

        assertThatThrownBy(() -> service.velocity(orgId, eventId, 7))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.velocity(orgId, eventId, 7))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(queries);
    }

    @Test
    void attendees_rejects_event_of_another_org_or_null_org() {
        when(events.findById(eventId))
                .thenReturn(Optional.of(eventOwnedBy(UUID.randomUUID())))
                .thenReturn(Optional.of(eventOwnedBy(null)));

        assertThatThrownBy(() -> service.attendees(orgId, eventId, null, 0, 20))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.attendees(orgId, eventId, null, 0, 20))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(queries);
    }

    @Test
    void attendeesCsv_rejects_event_of_another_org_or_null_org() {
        when(events.findById(eventId))
                .thenReturn(Optional.of(eventOwnedBy(UUID.randomUUID())))
                .thenReturn(Optional.of(eventOwnedBy(null)));

        assertThatThrownBy(() -> service.attendeesCsv(orgId, eventId))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.attendeesCsv(orgId, eventId))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(queries);
    }

    // -- inventory split ---------------------------------------------------

    @Test
    void inventory_counts_sold_and_booked_as_sold_and_unknown_status_in_capacity_only() {
        givenEventInOrg();
        givenOrgWithPlan(Plan.FREE);
        when(queries.seatStatusBreakdown(eventId)).thenReturn(List.of(
                seatRow("AVAILABLE", 5L),
                seatRow("HELD", 2L),
                seatRow("SOLD", 3L),
                seatRow("BOOKED", 4),
                seatRow("BLOCKED", 1L)));
        when(queries.grossForEvent(eventId)).thenReturn(BigDecimal.ZERO);

        OrganizerEventSummary summary = service.eventSummary(orgId, eventId);

        EventInventory inv = summary.inventory();
        assertThat(inv.available()).isEqualTo(5);
        assertThat(inv.held()).isEqualTo(2);
        assertThat(inv.sold()).isEqualTo(7);
        assertThat(inv.comped()).isZero();
        assertThat(inv.capacity()).isEqualTo(15);
    }

    // -- fee and payout maths ---------------------------------------------

    @Test
    void financials_use_plan_fee_stripe_fee_and_payout_formula() {
        givenEventInOrg();
        givenOrgWithPlan(Plan.FREE); // 250 bps
        when(queries.seatStatusBreakdown(eventId)).thenReturn(List.of(
                seatRow("SOLD", 3L),
                seatRow("BOOKED", 4L),
                seatRow("AVAILABLE", 10L)));
        when(queries.grossForEvent(eventId)).thenReturn(new BigDecimal("1000.00"));

        EventFinancials f = service.eventSummary(orgId, eventId).financials();

        assertThat(f.platformFeeBps()).isEqualTo(250);
        assertThat(f.gross()).isEqualByComparingTo("1000.00");
        // 1000 x 250 / 10000
        assertThat(f.platformFee()).isEqualTo(new BigDecimal("25.00"));
        // 1000 x 0.029 + 0.30 x 7 sold
        assertThat(f.stripeFee()).isEqualTo(new BigDecimal("31.10"));
        // 1000 - 25.00 - 31.10
        assertThat(f.payoutEstimate()).isEqualTo(new BigDecimal("943.90"));
    }

    @Test
    void platform_fee_rounds_half_up_at_scale_two() {
        givenEventInOrg();
        givenOrgWithPlan(Plan.FREE); // 250 bps
        when(queries.seatStatusBreakdown(eventId)).thenReturn(List.of());
        // 0.20 x 250 / 10000 = 0.005 exactly: HALF_UP gives 0.01, HALF_EVEN or DOWN would give 0.00
        when(queries.grossForEvent(eventId)).thenReturn(new BigDecimal("0.20"));

        EventFinancials f = service.eventSummary(orgId, eventId).financials();

        assertThat(f.platformFee()).isEqualTo(new BigDecimal("0.01"));
    }

    @Test
    void stripe_fee_rounds_half_up_at_scale_two() {
        givenEventInOrg();
        givenOrgWithPlan(Plan.ENTERPRISE);
        when(queries.seatStatusBreakdown(eventId)).thenReturn(List.of());
        // 0.50 x 0.029 = 0.0145 -> 0.01; 0.55 x 0.029 = 0.01595 -> 0.02
        when(queries.grossForEvent(eventId)).thenReturn(new BigDecimal("0.55"));

        EventFinancials f = service.eventSummary(orgId, eventId).financials();

        assertThat(f.stripeFee()).isEqualTo(new BigDecimal("0.02"));
        assertThat(f.payoutEstimate()).isEqualTo(new BigDecimal("0.53"));
    }

    @Test
    void null_plan_gives_zero_basis_points_and_zero_platform_fee() {
        givenEventInOrg();
        givenOrgWithPlan(null);
        when(queries.seatStatusBreakdown(eventId)).thenReturn(
                List.<Object[]>of(seatRow("SOLD", 10L)));
        when(queries.grossForEvent(eventId)).thenReturn(new BigDecimal("500.00"));

        EventFinancials f = service.eventSummary(orgId, eventId).financials();

        assertThat(f.platformFeeBps()).isZero();
        assertThat(f.platformFee()).isEqualByComparingTo("0");
        // 500 x 0.029 + 0.30 x 10 = 17.50
        assertThat(f.stripeFee()).isEqualTo(new BigDecimal("17.50"));
        assertThat(f.payoutEstimate()).isEqualTo(new BigDecimal("482.50"));
    }

    @Test
    void missing_organization_is_not_found_when_building_financials() {
        givenEventInOrg();
        when(queries.seatStatusBreakdown(eventId)).thenReturn(List.of());
        when(queries.grossForEvent(eventId)).thenReturn(BigDecimal.ZERO);
        when(organizations.findById(orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.eventSummary(orgId, eventId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // -- velocity ----------------------------------------------------------

    @Test
    void velocity_days_below_one_become_one() {
        givenEventInOrg();
        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);

        Instant before = Instant.now();
        service.velocity(orgId, eventId, 0);
        service.velocity(orgId, eventId, -5);
        Instant after = Instant.now();

        verify(queries, times(2)).velocity(eq(eventId), since.capture());
        for (Instant captured : since.getAllValues()) {
            assertThat(captured).isBetween(
                    before.minus(1, ChronoUnit.DAYS), after.minus(1, ChronoUnit.DAYS));
        }
    }

    @Test
    void velocity_uses_requested_days_when_valid() {
        givenEventInOrg();
        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);

        Instant before = Instant.now();
        service.velocity(orgId, eventId, 7);
        Instant after = Instant.now();

        verify(queries).velocity(eq(eventId), since.capture());
        assertThat(since.getValue()).isBetween(
                before.minus(7, ChronoUnit.DAYS), after.minus(7, ChronoUnit.DAYS));
    }

    // -- attendee paging ---------------------------------------------------

    @Test
    void attendees_size_is_clamped_to_one_through_200() {
        givenEventInOrg();

        assertThat(service.attendees(orgId, eventId, "q", 0, 0).size()).isEqualTo(1);
        assertThat(service.attendees(orgId, eventId, "q", 0, -10).size()).isEqualTo(1);
        assertThat(service.attendees(orgId, eventId, "q", 0, 1).size()).isEqualTo(1);
        assertThat(service.attendees(orgId, eventId, "q", 0, 50).size()).isEqualTo(50);
        assertThat(service.attendees(orgId, eventId, "q", 0, 200).size()).isEqualTo(200);
        assertThat(service.attendees(orgId, eventId, "q", 0, 201).size()).isEqualTo(200);
        assertThat(service.attendees(orgId, eventId, "q", 0, 5000).size()).isEqualTo(200);

        verify(queries, times(3)).attendees(eventId, "q", 0, 1);
        verify(queries).attendees(eventId, "q", 0, 50);
        verify(queries, times(3)).attendees(eventId, "q", 0, 200);
    }

    @Test
    void attendees_negative_page_becomes_zero_and_valid_page_is_kept() {
        givenEventInOrg();

        assertThat(service.attendees(orgId, eventId, null, -3, 20).page()).isZero();
        assertThat(service.attendees(orgId, eventId, null, 4, 20).page()).isEqualTo(4);

        verify(queries).attendees(eventId, null, 0, 20);
        verify(queries).attendees(eventId, null, 4, 20);
    }

    @Test
    void attendees_returns_rows_and_total_from_repository() {
        givenEventInOrg();
        AttendeeRow row = new AttendeeRow(UUID.randomUUID(), UUID.randomUUID(), "a@example.com",
                "GA", "A", "1", new BigDecimal("25.00"), "SOLD", Instant.parse("2030-01-01T10:00:00Z"));
        when(queries.countAttendees(eventId, "a")).thenReturn(42L);
        when(queries.attendees(eventId, "a", 1, 10)).thenReturn(List.of(row));

        AttendeePage page = service.attendees(orgId, eventId, "a", 1, 10);

        assertThat(page.total()).isEqualTo(42);
        assertThat(page.attendees()).containsExactly(row);
        assertThat(page.page()).isEqualTo(1);
        assertThat(page.size()).isEqualTo(10);
    }

    // -- CSV export --------------------------------------------------------

    @Test
    void csv_with_no_attendees_is_header_only() {
        givenEventInOrg();
        when(queries.countAttendees(eventId, null)).thenReturn(0L);
        when(queries.attendees(eventId, null, 0, 0)).thenReturn(List.of());

        String csv = service.attendeesCsv(orgId, eventId);

        assertThat(csv).isEqualTo("ticket_id,order_id,email,section,row,seat,price,status,issued_at\n");
    }

    @Test
    void csv_quotes_comma_quote_and_newline_and_blanks_null_cells() {
        givenEventInOrg();
        UUID ticket1 = UUID.randomUUID();
        UUID order1 = UUID.randomUUID();
        UUID ticket2 = UUID.randomUUID();
        UUID order2 = UUID.randomUUID();
        Instant issued = Instant.parse("2030-01-01T10:00:00Z");
        AttendeeRow quoted = new AttendeeRow(ticket1, order1, "jane,doe@example.com",
                "Say \"VIP\"", "A\nB", "12", new BigDecimal("25.50"), "SOLD", issued);
        AttendeeRow blanks = new AttendeeRow(ticket2, order2, null,
                null, null, null, null, "BOOKED", issued);
        when(queries.countAttendees(eventId, null)).thenReturn(2L);
        when(queries.attendees(eventId, null, 0, 2)).thenReturn(List.of(quoted, blanks));

        String csv = service.attendeesCsv(orgId, eventId);

        String expected = "ticket_id,order_id,email,section,row,seat,price,status,issued_at\n"
                + ticket1 + "," + order1 + ",\"jane,doe@example.com\",\"Say \"\"VIP\"\"\","
                + "\"A\nB\",12,25.50,SOLD," + issued + "\n"
                + ticket2 + "," + order2 + ",,,,,," + "BOOKED," + issued + "\n";
        assertThat(csv).isEqualTo(expected);
    }

    @Test
    void csv_leaves_plain_values_unquoted_and_quotes_carriage_return() {
        givenEventInOrg();
        UUID ticket = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        Instant issued = Instant.parse("2030-01-01T10:00:00Z");
        AttendeeRow row = new AttendeeRow(ticket, order, "plain@example.com",
                "GA", "R\r1", "7", new BigDecimal("10"), "SOLD", issued);
        when(queries.countAttendees(eventId, null)).thenReturn(1L);
        when(queries.attendees(eventId, null, 0, 1)).thenReturn(List.of(row));

        String csv = service.attendeesCsv(orgId, eventId);

        assertThat(csv).contains(ticket + "," + order + ",plain@example.com,GA,\"R\r1\",7,10,SOLD,");
    }
}
