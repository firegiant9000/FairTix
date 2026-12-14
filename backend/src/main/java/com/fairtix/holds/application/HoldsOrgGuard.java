package com.fairtix.holds.application;

import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.holds.infrastructure.EventHoldRepository;
import com.fairtix.tickets.infrastructure.TicketRepository;
import jakarta.transaction.Transactional;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * The comp, hold, will-call and inventory endpoints carry no {@code orgId} in their path:
 * {@code OrgScopeInterceptor} checks the caller's permission on the org named by the
 * {@code X-Organization-Id} header, and these checks confirm the event, hold or ticket
 * the request names belongs to that same org. Without them a member of one org could act
 * on another org's events by sending their own org in the header.
 *
 * <p>A resource that is missing and one owned by another org (or by no org) give the
 * same 404, so the response does not reveal which ids exist elsewhere.
 */
@Service
public class HoldsOrgGuard {

  private final EventRepository events;
  private final EventHoldRepository holds;
  private final TicketRepository tickets;

  public HoldsOrgGuard(EventRepository events, EventHoldRepository holds, TicketRepository tickets) {
    this.events = events;
    this.holds = holds;
    this.tickets = tickets;
  }

  @Transactional
  public void requireEvent(UUID orgId, UUID eventId) {
    Event event = eventId == null ? null : events.findById(eventId).orElse(null);
    if (!ownedBy(event, orgId)) {
      throw new ResourceNotFoundException("Event not found in organization");
    }
  }

  @Transactional
  public void requireHold(UUID orgId, UUID holdId) {
    Event event = holdId == null ? null
        : holds.findById(holdId).map(h -> h.getEvent()).orElse(null);
    if (!ownedBy(event, orgId)) {
      throw new ResourceNotFoundException("Hold not found in organization");
    }
  }

  @Transactional
  public void requireTicket(UUID orgId, UUID ticketId) {
    Event event = ticketId == null ? null
        : tickets.findById(ticketId).map(t -> t.getEvent()).orElse(null);
    if (!ownedBy(event, orgId)) {
      throw new ResourceNotFoundException("Ticket not found in organization");
    }
  }

  private static boolean ownedBy(Event event, UUID orgId) {
    return event != null && orgId != null && orgId.equals(event.getOrganizationId());
  }
}
