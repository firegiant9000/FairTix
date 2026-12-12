package com.fairtix.reports.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.payments.application.StripeConnectService;
import com.fairtix.reports.domain.StripePayoutRecord;
import com.fairtix.reports.infrastructure.ReportQueryRepository;
import com.fairtix.reports.infrastructure.StripePayoutRecordRepository;
import com.stripe.model.Payout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PayoutReportServiceTest {

  @Mock StripePayoutRecordRepository payouts;
  @Mock ReportQueryRepository queries;
  @Mock StripeConnectService connectService;
  @Mock OrganizationRepository organizations;
  @Mock AuditService audit;

  PayoutReportService service;
  final UUID orgId = UUID.randomUUID();

  @BeforeEach
  void setUp() {
    lenient().when(organizations.findById(orgId))
        .thenReturn(Optional.of(new Organization("Org", "org", "o@example.com")));
    service = new PayoutReportService(payouts, queries, connectService, organizations, audit);
  }

  private Payout paidPayout() {
    Payout p = new Payout();
    p.setId("po_1");
    p.setAmount(1000L);
    p.setCurrency("usd");
    p.setStatus("paid");
    return p;
  }

  @Test
  void firstSyncOfPaidPayoutSetsPaidAt() {
    when(payouts.findByStripePayoutId("po_1")).thenReturn(Optional.empty());
    Instant before = Instant.now();

    service.syncPayout(orgId, paidPayout());

    var captor = ArgumentCaptor.forClass(StripePayoutRecord.class);
    verify(payouts).save(captor.capture());
    assertThat(captor.getValue().getPaidAt()).isNotNull().isAfterOrEqualTo(before);
  }

  @Test
  void secondSyncOfPaidPayoutKeepsFirstPaidAt() {
    Instant first = Instant.parse("2026-01-01T00:00:00Z");
    var existing = new StripePayoutRecord(null, "po_1", java.math.BigDecimal.TEN, "usd",
        "paid", null, first, null, null, "{}");
    when(payouts.findByStripePayoutId("po_1")).thenReturn(Optional.of(existing));

    service.syncPayout(orgId, paidPayout());

    assertThat(existing.getPaidAt()).isEqualTo(first);
  }

  @Test
  void transitionToPaidSetsPaidAt() {
    var existing = new StripePayoutRecord(null, "po_1", java.math.BigDecimal.TEN, "usd",
        "pending", null, null, null, null, "{}");
    when(payouts.findByStripePayoutId("po_1")).thenReturn(Optional.of(existing));

    service.syncPayout(orgId, paidPayout());

    assertThat(existing.getPaidAt()).isNotNull();
  }
}
