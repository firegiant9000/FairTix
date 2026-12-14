package com.fairtix.reports.application;

import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.reports.domain.EventSettlement;
import com.fairtix.reports.dto.ReportDtos.TaxEventRow;
import com.fairtix.reports.dto.ReportDtos.TaxThreshold;
import com.fairtix.reports.dto.ReportDtos.TaxYearExport;
import com.fairtix.reports.infrastructure.EventSettlementRepository;
import com.fairtix.reports.infrastructure.ReportQueryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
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

/**
 * Mockito unit test for {@link TaxReportService}: the 1099-K alert boundary,
 * the per-event versus organisation tax rate, and updateTaxConfig validation.
 * The eventTaxOverrides content of {@code threshold} is deliberately not asserted.
 */
class TaxReportServiceTest {

  private final UUID orgId = UUID.randomUUID();
  private final int year = 2025;

  private ReportQueryRepository queries;
  private OrganizationRepository organizations;
  private EventSettlementRepository settlements;
  private TaxReportService service;
  private Organization org;

  @BeforeEach
  void setUp() {
    queries = mock(ReportQueryRepository.class);
    organizations = mock(OrganizationRepository.class);
    settlements = mock(EventSettlementRepository.class);
    service = new TaxReportService(queries, organizations, settlements);

    org = new Organization("Test Org", "test-org", "org@example.test");
    when(organizations.findById(orgId)).thenReturn(Optional.of(org));
    when(organizations.save(any(Organization.class))).thenAnswer(inv -> inv.getArgument(0));
  }

  private TaxThreshold thresholdFor(String gross) {
    when(queries.orgYtdGrossAndCount(orgId, year))
        .thenReturn(new Object[] {new BigDecimal(gross), 3L});
    return service.threshold(orgId, year);
  }

  // ---- 1099-K alert ----

  @Test
  void alertIsFalseJustBelowEightyPercentOfThreshold() {
    // 80% of 5000.00 is 4000.00; 3999.50 is 0.7999 of the threshold.
    TaxThreshold t = thresholdFor("3999.50");

    assertThat(t.pctOfThreshold()).isEqualByComparingTo("0.7999");
    assertThat(t.alert()).isFalse();
  }

  @Test
  void alertIsTrueAtExactlyEightyPercentOfThreshold() {
    TaxThreshold t = thresholdFor("4000.00");

    assertThat(t.pctOfThreshold()).isEqualByComparingTo("0.8000");
    assertThat(t.alert()).isTrue();
  }

  @Test
  void alertIsTrueAboveEightyPercentOfThreshold() {
    TaxThreshold t = thresholdFor("5000.00");

    assertThat(t.alert()).isTrue();
  }

  // ---- yearlyExport rate selection ----

  private List<Object[]> rows(Object[] row) {
    List<Object[]> list = new java.util.ArrayList<>();
    list.add(row);
    return list;
  }

  private Object[] taxRow(UUID eventId, String title, String gross) {
    return new Object[] {eventId, title, Timestamp.from(Instant.parse("2025-06-15T20:00:00Z")),
        new BigDecimal(gross)};
  }

  private EventSettlement settlementWithRate(UUID eventId, BigDecimal rate) {
    EventSettlement s = new EventSettlement(eventId);
    s.updateConfig(null, null, null, rate, null);
    return s;
  }

  @Test
  void yearlyExportUsesEventOverrideRateWhenPresent() {
    UUID eventId = UUID.randomUUID();
    org.setDefaultTaxRatePct(new BigDecimal("0.0500"));
    when(queries.taxRowsForYear(orgId, year)).thenReturn(rows(taxRow(eventId, "Show", "1000.00")));
    when(settlements.findByEventId(eventId))
        .thenReturn(Optional.of(settlementWithRate(eventId, new BigDecimal("0.1000"))));

    TaxYearExport export = service.yearlyExport(orgId, year);

    assertThat(export.rows()).hasSize(1);
    TaxEventRow row = export.rows().get(0);
    assertThat(row.taxRatePct()).isEqualByComparingTo("0.1000");
    assertThat(row.taxCollected()).isEqualByComparingTo("100.00");
    assertThat(export.totalTaxCollected()).isEqualByComparingTo("100.00");
  }

  @Test
  void yearlyExportUsesOrganisationDefaultWhenNoSettlement() {
    UUID eventId = UUID.randomUUID();
    org.setDefaultTaxRatePct(new BigDecimal("0.0500"));
    when(queries.taxRowsForYear(orgId, year)).thenReturn(rows(taxRow(eventId, "Show", "1000.00")));
    when(settlements.findByEventId(eventId)).thenReturn(Optional.empty());

    TaxYearExport export = service.yearlyExport(orgId, year);

    TaxEventRow row = export.rows().get(0);
    assertThat(row.taxRatePct()).isEqualByComparingTo("0.0500");
    assertThat(row.taxCollected()).isEqualByComparingTo("50.00");
  }

  @Test
  void yearlyExportUsesOrganisationDefaultWhenSettlementHasNoRate() {
    UUID eventId = UUID.randomUUID();
    org.setDefaultTaxRatePct(new BigDecimal("0.0500"));
    when(queries.taxRowsForYear(orgId, year)).thenReturn(rows(taxRow(eventId, "Show", "1000.00")));
    when(settlements.findByEventId(eventId))
        .thenReturn(Optional.of(settlementWithRate(eventId, null)));

    TaxYearExport export = service.yearlyExport(orgId, year);

    assertThat(export.rows().get(0).taxRatePct()).isEqualByComparingTo("0.0500");
    assertThat(export.rows().get(0).taxCollected()).isEqualByComparingTo("50.00");
  }

  // ---- updateTaxConfig ----

  @Test
  void updateTaxConfigStoresStateUpperCased() {
    Organization saved = service.updateTaxConfig(orgId, "ny", null, null, null);

    assertThat(saved.getTaxState()).isEqualTo("NY");
  }

  @Test
  void updateTaxConfigAcceptsRateOfZeroAndOne() {
    assertThat(service.updateTaxConfig(orgId, null, BigDecimal.ZERO, null, null)
        .getDefaultTaxRatePct()).isEqualByComparingTo("0");
    assertThat(service.updateTaxConfig(orgId, null, BigDecimal.ONE, null, null)
        .getDefaultTaxRatePct()).isEqualByComparingTo("1");
  }

  @Test
  void updateTaxConfigRefusesRateBelowZero() {
    assertThatThrownBy(() -> service.updateTaxConfig(orgId, null, new BigDecimal("-0.0001"), null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("between 0 and 1");
    verify(organizations, never()).save(any(Organization.class));
  }

  @Test
  void updateTaxConfigRefusesRateAboveOne() {
    assertThatThrownBy(() -> service.updateTaxConfig(orgId, null, new BigDecimal("1.0001"), null, null))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("between 0 and 1");
    verify(organizations, never()).save(any(Organization.class));
  }
}
