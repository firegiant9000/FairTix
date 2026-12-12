package com.fairtix.reports.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.common.ResourceNotFoundException;
import com.fairtix.organizations.domain.Organization;
import com.fairtix.organizations.infrastructure.OrganizationRepository;
import com.fairtix.payments.application.StripeConnectService;
import com.fairtix.reports.domain.StripePayoutRecord;
import com.fairtix.reports.dto.ReportDtos.PayoutRow;
import com.fairtix.reports.infrastructure.ReportQueryRepository;
import com.fairtix.reports.infrastructure.StripePayoutRecordRepository;
import com.stripe.model.Payout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PayoutReportServiceTest {

    @Mock private StripePayoutRecordRepository payouts;
    @Mock private ReportQueryRepository queries;
    @Mock private StripeConnectService connectService;
    @Mock private OrganizationRepository organizations;
    @Mock private AuditService audit;

    private PayoutReportService service;
    private final UUID orgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new PayoutReportService(payouts, queries, connectService, organizations, audit);
    }

    private void orgExists() {
        Organization org = mock(Organization.class);
        lenient().when(org.getId()).thenReturn(orgId);
        when(organizations.findById(orgId)).thenReturn(Optional.of(org));
    }

    private static Payout payout(String id, Long amount, String currency, String status) {
        Payout p = new Payout();
        p.setId(id);
        p.setAmount(amount);
        p.setCurrency(currency);
        p.setStatus(status);
        return p;
    }

    private StripePayoutRecord savedRecord() {
        ArgumentCaptor<StripePayoutRecord> captor = ArgumentCaptor.forClass(StripePayoutRecord.class);
        verify(payouts).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void syncPayout_convertsCentsToDollarsAndLowerCasesCurrency() {
        orgExists();
        when(payouts.findByStripePayoutId("po_1")).thenReturn(Optional.empty());

        service.syncPayout(orgId, payout("po_1", 12345L, "USD", "pending"));

        StripePayoutRecord saved = savedRecord();
        assertThat(saved.getOrganizationId()).isEqualTo(orgId);
        assertThat(saved.getStripePayoutId()).isEqualTo("po_1");
        assertThat(saved.getAmount()).isEqualByComparingTo(new BigDecimal("123.45"));
        assertThat(saved.getCurrency()).isEqualTo("usd");
        assertThat(saved.getStatus()).isEqualTo("pending");
        assertThat(saved.getPaidAt()).isNull();
    }

    @Test
    void syncPayout_defaultsCurrencyToUsdAndMissingAmountToZero() {
        orgExists();
        when(payouts.findByStripePayoutId("po_2")).thenReturn(Optional.empty());

        service.syncPayout(orgId, payout("po_2", null, null, "pending"));

        StripePayoutRecord saved = savedRecord();
        assertThat(saved.getCurrency()).isEqualTo("usd");
        assertThat(saved.getAmount()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void syncPayout_unknownOrganisationThrowsNotFound() {
        when(organizations.findById(orgId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.syncPayout(orgId, payout("po_3", 100L, "usd", "paid")))
            .isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(payouts, audit);
    }

    @Test
    void syncPayout_existingPayoutIsUpdatedNotSavedAgain() {
        orgExists();
        StripePayoutRecord existing = mock(StripePayoutRecord.class);
        when(payouts.findByStripePayoutId("po_4")).thenReturn(Optional.of(existing));

        Payout p = payout("po_4", 5000L, "usd", "failed");
        p.setFailureCode("account_closed");
        p.setFailureMessage("Account closed");
        service.syncPayout(orgId, p);

        verify(existing).updateFrom(eq("failed"), any(), any(), eq("account_closed"),
            eq("Account closed"), anyString());
        verify(payouts, never()).save(any());
    }

    @Test
    void syncPayout_paidStatusWritesPaidAuditAndSetsPaidAt() {
        orgExists();
        when(payouts.findByStripePayoutId("po_5")).thenReturn(Optional.empty());

        service.syncPayout(orgId, payout("po_5", 2500L, "usd", "paid"));

        assertThat(savedRecord().getPaidAt()).isNotNull();
        verify(audit).logInCurrentTransaction(null, "STRIPE_PAYOUT_PAID", "ORGANIZATION", orgId,
            "payout=po_5 amount=25.00");
        verifyNoMoreInteractions(audit);
    }

    @Test
    void syncPayout_failedStatusWritesFailedAuditWithCode() {
        orgExists();
        when(payouts.findByStripePayoutId("po_6")).thenReturn(Optional.empty());

        Payout p = payout("po_6", 2500L, "usd", "failed");
        p.setFailureCode("insufficient_funds");
        service.syncPayout(orgId, p);

        verify(audit).logInCurrentTransaction(null, "STRIPE_PAYOUT_FAILED", "ORGANIZATION", orgId,
            "payout=po_6 code=insufficient_funds");
        verifyNoMoreInteractions(audit);
    }

    @Test
    void syncPayout_otherStatusesWriteNoAudit() {
        orgExists();
        when(payouts.findByStripePayoutId(anyString())).thenReturn(Optional.empty());

        service.syncPayout(orgId, payout("po_7", 100L, "usd", "pending"));
        service.syncPayout(orgId, payout("po_8", 100L, "usd", "in_transit"));
        service.syncPayout(orgId, payout("po_9", 100L, "usd", null));

        verifyNoInteractions(audit);
    }

    @Test
    void syncRecentFromStripe_connectDisabledReturnsZeroWithoutCallingStripe() {
        when(connectService.isEnabled()).thenReturn(false);

        int synced = service.syncRecentFromStripe(orgId, 10);

        assertThat(synced).isZero();
        verify(connectService, never()).listPayouts(any(), anyInt());
        verifyNoInteractions(organizations, payouts, audit);
    }

    @Test
    void syncRecentFromStripe_upsertsEachPayoutAndReturnsCount() {
        when(connectService.isEnabled()).thenReturn(true);
        when(connectService.listPayouts(orgId, 2)).thenReturn(List.of(
            payout("po_a", 100L, "usd", "pending"), payout("po_b", 200L, "usd", "pending")));
        orgExists();
        when(payouts.findByStripePayoutId(anyString())).thenReturn(Optional.empty());

        assertThat(service.syncRecentFromStripe(orgId, 2)).isEqualTo(2);

        verify(payouts, org.mockito.Mockito.times(2)).save(any(StripePayoutRecord.class));
    }

    private StripePayoutRecord recordPaidAt(String id, Instant paidAt) {
        return new StripePayoutRecord(orgId, id, new BigDecimal("10.00"), "usd", "paid",
            LocalDate.now(), paidAt, null, null, "{}");
    }

    private List<String> recentIds(int days) {
        return service.recentPayouts(orgId, days).stream().map(PayoutRow::stripePayoutId).toList();
    }

    @Test
    void recentPayouts_daysBelowOneIsClampedToOneDay() {
        Instant now = Instant.now();
        when(payouts.findAllByOrganizationIdOrderByPaidAtDescCreatedAtDesc(orgId)).thenReturn(List.of(
            recordPaidAt("po_recent", now.minus(12, ChronoUnit.HOURS)),
            recordPaidAt("po_old", now.minus(2, ChronoUnit.DAYS))));
        when(queries.eventsForPayoutWindow(any(), any(), any())).thenReturn(List.of());

        assertThat(recentIds(0)).containsExactly("po_recent");
        assertThat(recentIds(-30)).containsExactly("po_recent");
    }

    @Test
    void recentPayouts_daysAboveMaximumIsClampedTo365() {
        Instant now = Instant.now();
        when(payouts.findAllByOrganizationIdOrderByPaidAtDescCreatedAtDesc(orgId)).thenReturn(List.of(
            recordPaidAt("po_300d", now.minus(300, ChronoUnit.DAYS)),
            recordPaidAt("po_400d", now.minus(400, ChronoUnit.DAYS))));
        when(queries.eventsForPayoutWindow(any(), any(), any())).thenReturn(List.of());

        assertThat(recentIds(100_000)).containsExactly("po_300d");
        assertThat(recentIds(365)).containsExactly("po_300d");
    }

    @Test
    void recentPayouts_payoutWithoutPaidAtIsAlwaysIncluded() {
        when(payouts.findAllByOrganizationIdOrderByPaidAtDescCreatedAtDesc(orgId)).thenReturn(List.of(
            recordPaidAt("po_unpaid", null)));
        when(queries.eventsForPayoutWindow(any(), any(), any())).thenReturn(List.of());

        assertThat(recentIds(1)).containsExactly("po_unpaid");
    }
}
