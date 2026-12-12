package com.fairtix.reports.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.reports.domain.EventSettlement;
import com.fairtix.reports.domain.SplitType;
import com.fairtix.reports.dto.ReportDtos.DosReport;
import com.fairtix.reports.dto.ReportDtos.SettlementConfigRequest;
import com.fairtix.reports.dto.ReportDtos.SettlementReport;
import com.fairtix.reports.infrastructure.EventSettlementRepository;
import com.fairtix.reports.infrastructure.ReportQueryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Pins the settlement config guards, finalisation rule, organisation check and the
 * refund-window boundaries. Pure Mockito: the report queries are stubbed with plain rows.
 */
class SettlementServiceTest {

  private static final Instant START = Instant.parse("2030-01-01T20:00:00Z");

  private ReportQueryRepository queries;
  private EventRepository events;
  private OrganizationRepository organizations;
  private EventSettlementRepository settlements;
  private AuditService audit;
  private SettlementService service;

  private UUID orgId;
  private UUID eventId;
  private UUID actorId;
  private Event event;

  @BeforeEach
  void setUp() {
    queries = mock(ReportQueryRepository.class);
    events = mock(EventRepository.class);
    organizations = mock(OrganizationRepository.class);
    settlements = mock(EventSettlementRepository.class);
    audit = mock(AuditService.class);
    service = new SettlementService(queries, events, organizations, settlements, audit);

    orgId = UUID.randomUUID();
    eventId = UUID.randomUUID();
    actorId = UUID.randomUUID();

    event = new Event("Test Show", null, START, UUID.randomUUID());
    event.setOrganizationId(orgId);
    when(events.findById(eventId)).thenReturn(Optional.of(event));
  }

  private static SettlementConfigRequest req(SplitType type, String artistPct, String takeOffTop) {
    return new SettlementConfigRequest(
        type,
        artistPct == null ? null : new BigDecimal(artistPct),
        takeOffTop == null ? null : new BigDecimal(takeOffTop),
        null,
        null);
  }

  // ------------------------------------------------------------ split guards

  @Test
  void flatPctWithoutArtistPctIsRefused() {
    assertThatThrownBy(() -> service.upsertConfig(orgId, eventId, actorId, req(SplitType.FLAT_PCT, null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("FLAT_PCT requires a non-negative artist_pct");
    verify(settlements, never()).save(any());
    verify(audit, never()).log(any(), anyString(), anyString(), any(), any());
  }

  @Test
  void flatPctWithNegativeArtistPctIsRefused() {
    assertThatThrownBy(() -> service.upsertConfig(orgId, eventId, actorId, req(SplitType.FLAT_PCT, "-0.01", null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("FLAT_PCT requires a non-negative artist_pct");
    verify(settlements, never()).save(any());
  }

  @Test
  void flatPctWithZeroArtistPctIsAccepted() {
    when(settlements.findByEventId(eventId)).thenReturn(Optional.empty());
    when(settlements.save(any(EventSettlement.class))).thenAnswer(inv -> inv.getArgument(0));

    var resp = service.upsertConfig(orgId, eventId, actorId, req(SplitType.FLAT_PCT, "0", null));

    assertThat(resp.splitType()).isEqualTo(SplitType.FLAT_PCT);
    assertThat(resp.artistPct()).isEqualByComparingTo("0");
  }

  @Test
  void doorDealWithoutArtistPctIsRefused() {
    assertThatThrownBy(() -> service.upsertConfig(orgId, eventId, actorId, req(SplitType.DOOR_DEAL, null, "500")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("DOOR_DEAL requires both artist_pct and venue_take_off_top");
    verify(settlements, never()).save(any());
  }

  @Test
  void doorDealWithoutVenueTakeOffTopIsRefused() {
    assertThatThrownBy(() -> service.upsertConfig(orgId, eventId, actorId, req(SplitType.DOOR_DEAL, "0.8", null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("DOOR_DEAL requires both artist_pct and venue_take_off_top");
    verify(settlements, never()).save(any());
  }

  // ------------------------------------------------------------ finalisation

  @Test
  void finalizeWithoutSplitConfiguredIsRefused() {
    // A settlement row exists (e.g. tax rate only) but no split type was ever set.
    EventSettlement noSplit = new EventSettlement(eventId);
    when(settlements.findByEventId(eventId)).thenReturn(Optional.of(noSplit));

    assertThatThrownBy(() -> service.finalizeSettlement(orgId, eventId, actorId))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Cannot finalize without a split configured");
    assertThat(noSplit.isFinalized()).isFalse();
    verify(settlements, never()).save(any());
    verify(audit, never()).log(any(), anyString(), anyString(), any(), any());
  }

  @Test
  void finalizeWithNoSettlementRowIsNotFound() {
    when(settlements.findByEventId(eventId)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.finalizeSettlement(orgId, eventId, actorId))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("No settlement configured for event " + eventId);
  }

  // ------------------------------------------------------------ organisation check

  @Test
  void eventOfAnotherOrganizationIsNotFound() {
    UUID otherOrg = UUID.randomUUID();

    assertThatThrownBy(() -> service.upsertConfig(otherOrg, eventId, actorId, req(SplitType.FLAT_PCT, "0.5", null)))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Event not found in organization");
    assertThatThrownBy(() -> service.finalizeSettlement(otherOrg, eventId, actorId))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Event not found in organization");
    assertThatThrownBy(() -> service.getConfig(otherOrg, eventId))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Event not found in organization");
    verify(settlements, never()).save(any());
  }

  @Test
  void eventWithoutOrganizationIsNotFound() {
    event.setOrganizationId(null);

    assertThatThrownBy(() -> service.getConfig(orgId, eventId))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Event not found in organization");
  }

  @Test
  void unknownEventIsNotFound() {
    UUID missing = UUID.randomUUID();
    when(events.findById(missing)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.getConfig(orgId, missing))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Event not found: " + missing);
  }

  // ------------------------------------------------------------ refund windows

  private static Object[] refund(String amount, Instant when) {
    return new Object[] {UUID.randomUUID(), new BigDecimal(amount), when == null ? null : Timestamp.from(when)};
  }

  private void stubOrgAndRefunds(Object[]... rows) {
    when(organizations.findById(orgId)).thenReturn(Optional.of(new Organization("Org", "org", "o@example.test")));
    when(settlements.findByEventId(eventId)).thenReturn(Optional.empty());
    when(queries.refundsForEvent(eventId)).thenReturn(List.of(rows));
  }

  @Test
  void preShowRefundsAreThoseStrictlyBeforeEventStart() {
    stubOrgAndRefunds(
        refund("1.00", START.minusMillis(1)),   // before start: pre-show
        refund("2.00", START),                  // exactly at start: not pre-show
        refund("4.00", START.plusSeconds(1)),   // after start: not pre-show
        refund("8.00", null));                  // no timestamp is treated as epoch: pre-show

    DosReport dos = service.dosReport(orgId, eventId);

    assertThat(dos.preShowRefunds()).isEqualByComparingTo("9.00");
  }

  @Test
  void postShowRefundsRunFromStartInclusiveToCutoffExclusive() {
    Instant cutoff = START.plus(24, ChronoUnit.HOURS);
    stubOrgAndRefunds(
        refund("1.00", START.minusMillis(1)),    // before start: pre-show only
        refund("2.00", START),                   // at start: in window
        refund("4.00", cutoff.minusMillis(1)),   // just inside the window
        refund("8.00", cutoff),                  // exactly at cutoff: outside
        refund("16.00", cutoff.plusSeconds(1))); // after cutoff: outside

    SettlementReport report = service.settlement(orgId, eventId);

    assertThat(report.postShowRefunds()).isEqualByComparingTo("6.00");
    assertThat(report.dosSnapshot().preShowRefunds()).isEqualByComparingTo("1.00");
  }
}
