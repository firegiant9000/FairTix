package com.fairtix.reports.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.reports.domain.EventSettlement;
import com.fairtix.reports.dto.ReportDtos.TaxThreshold;
import com.fairtix.reports.infrastructure.EventSettlementRepository;
import com.fairtix.support.PostgresIT;
import com.fairtix.users.domain.User;
import com.fairtix.users.infrastructure.UserRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.Year;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The 1099-K threshold report of one organisation lists only that organisation's per-event
 * tax overrides, never another organisation's event ids or rates.
 */
class TaxThresholdOrgScopeIT extends PostgresIT {

  @Autowired private TaxReportService taxReportService;
  @Autowired private OrganizationRepository organizationRepository;
  @Autowired private EventRepository eventRepository;
  @Autowired private EventSettlementRepository settlementRepository;
  @Autowired private UserRepository userRepository;

  private UUID organizerId;

  @BeforeEach
  void setUp() {
    User u = new User();
    u.setEmail("tax-scope-" + UUID.randomUUID() + "@test.com");
    u.setPassword("$2a$10$dummyhashfortest");
    u.setEmailVerified(true);
    organizerId = userRepository.save(u).getId();
  }

  @Test
  void threshold_listsOnlyTheRequestingOrganisationsOverrides() {
    UUID orgA = org("Tax Org A");
    UUID orgB = org("Tax Org B");
    UUID eventA = eventWithOverride(orgA, new BigDecimal("0.0825"));
    UUID eventB = eventWithOverride(orgB, new BigDecimal("0.0600"));

    int year = Year.now(ZoneOffset.UTC).getValue();
    TaxThreshold forA = taxReportService.threshold(orgA, year);
    TaxThreshold forB = taxReportService.threshold(orgB, year);

    assertThat(forA.eventTaxOverrides()).containsOnlyKeys(eventA);
    assertThat(forA.eventTaxOverrides().get(eventA)).isEqualByComparingTo("0.0825");
    assertThat(forB.eventTaxOverrides()).containsOnlyKeys(eventB);
  }

  @Test
  void threshold_leavesOutSettlementsWithoutAnOverride() {
    UUID orgA = org("Tax Org C");
    UUID withRate = eventWithOverride(orgA, new BigDecimal("0.0500"));
    eventWithOverride(orgA, null);

    TaxThreshold report = taxReportService.threshold(orgA, Year.now(ZoneOffset.UTC).getValue());

    assertThat(report.eventTaxOverrides()).containsOnlyKeys(withRate);
  }

  private UUID org(String name) {
    return organizationRepository.save(
        new Organization(name, "tax-" + UUID.randomUUID(), "tax@test")).getId();
  }

  private UUID eventWithOverride(UUID orgId, BigDecimal rate) {
    Event event = new Event("Tax scope event", null, Instant.now().plusSeconds(86400), organizerId);
    event.setOrganizationId(orgId);
    UUID eventId = eventRepository.save(event).getId();
    EventSettlement settlement = new EventSettlement(eventId);
    settlement.updateConfig(null, null, null, rate, null);
    settlementRepository.save(settlement);
    return eventId;
  }
}
