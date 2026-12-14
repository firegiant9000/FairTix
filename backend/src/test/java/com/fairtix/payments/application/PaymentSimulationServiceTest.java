package com.fairtix.payments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.fairtix.audit.application.AuditService;
import com.fairtix.payments.domain.PaymentRecord;
import com.fairtix.payments.domain.PaymentStatus;
import com.fairtix.payments.infrastructure.PaymentRecordRepository;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class PaymentSimulationServiceTest {

  private PaymentRecordRepository paymentRecordRepository;
  private AuditService auditService;
  private PaymentSimulationService service;

  private final UUID orderId = UUID.randomUUID();
  private final UUID userId = UUID.randomUUID();
  private final BigDecimal amount = new BigDecimal("42.50");

  @BeforeEach
  void setUp() {
    paymentRecordRepository = mock(PaymentRecordRepository.class);
    auditService = mock(AuditService.class);
    service = new PaymentSimulationService(paymentRecordRepository, auditService);
    when(paymentRecordRepository.save(any(PaymentRecord.class))).thenAnswer(inv -> {
      PaymentRecord record = inv.getArgument(0);
      ReflectionTestUtils.setField(record, "id", UUID.randomUUID());
      return record;
    });
  }

  @Test
  void forcedSuccess_savesSuccessRecordAndAuditsProcessed() {
    PaymentRecord result = service.processPayment(orderId, userId, amount, "AUD", PaymentStatus.SUCCESS);

    assertThat(result.getStatus()).isEqualTo(PaymentStatus.SUCCESS);
    assertThat(result.getFailureReason()).isNull();
    assertThat(result.getTransactionId()).startsWith("sim_").doesNotContain("-");
    verify(paymentRecordRepository).save(result);
    verify(auditService).logInCurrentTransaction(userId, "PAYMENT_PROCESSED", "PAYMENT", result.getId(), null);
    verifyNoMoreInteractions(auditService);
  }

  @Test
  void forcedFailure_hasDeclinedReasonAndAuditsFailed() {
    PaymentRecord result = service.processPayment(orderId, userId, amount, "AUD", PaymentStatus.FAILURE);

    assertThat(result.getStatus()).isEqualTo(PaymentStatus.FAILURE);
    assertThat(result.getFailureReason()).isEqualTo("Simulated payment declined");
    verify(auditService).logInCurrentTransaction(
        userId, "PAYMENT_FAILED", "PAYMENT", result.getId(), "outcome=FAILURE");
    verifyNoMoreInteractions(auditService);
  }

  @Test
  void forcedCancelled_hasCancelledReasonAndAuditsFailed() {
    PaymentRecord result = service.processPayment(orderId, userId, amount, "AUD", PaymentStatus.CANCELLED);

    assertThat(result.getStatus()).isEqualTo(PaymentStatus.CANCELLED);
    assertThat(result.getFailureReason()).isEqualTo("Payment cancelled by user");
    verify(auditService).logInCurrentTransaction(
        userId, "PAYMENT_FAILED", "PAYMENT", result.getId(), "outcome=CANCELLED");
    verifyNoMoreInteractions(auditService);
  }

  @Test
  void passesThroughOrderUserAmountAndCurrency() {
    PaymentRecord result = service.processPayment(orderId, userId, amount, "NZD", PaymentStatus.SUCCESS);

    assertThat(result.getOrderId()).isEqualTo(orderId);
    assertThat(result.getUserId()).isEqualTo(userId);
    assertThat(result.getAmount()).isEqualByComparingTo(amount);
    assertThat(result.getCurrency()).isEqualTo("NZD");
  }

  @Test
  void twoCalls_getDifferentTransactionIds() {
    PaymentRecord first = service.processPayment(orderId, userId, amount, "AUD", PaymentStatus.SUCCESS);
    PaymentRecord second = service.processPayment(orderId, userId, amount, "AUD", PaymentStatus.SUCCESS);

    assertThat(first.getTransactionId()).isNotEqualTo(second.getTransactionId());
  }

  @Test
  void nullOutcome_picksOneOfTheThreeStatuses() {
    PaymentRecord result = service.processPayment(orderId, userId, amount, "AUD", null);

    assertThat(result.getStatus()).isIn(
        PaymentStatus.SUCCESS, PaymentStatus.FAILURE, PaymentStatus.CANCELLED);
    if (result.getStatus() == PaymentStatus.SUCCESS) {
      assertThat(result.getFailureReason()).isNull();
      verify(auditService).logInCurrentTransaction(
          userId, "PAYMENT_PROCESSED", "PAYMENT", result.getId(), null);
    } else {
      assertThat(result.getFailureReason()).isEqualTo(
          result.getStatus() == PaymentStatus.FAILURE
              ? "Simulated payment declined" : "Payment cancelled by user");
      verify(auditService).logInCurrentTransaction(
          userId, "PAYMENT_FAILED", "PAYMENT", result.getId(), "outcome=" + result.getStatus());
    }
    verifyNoMoreInteractions(auditService);
  }
}
