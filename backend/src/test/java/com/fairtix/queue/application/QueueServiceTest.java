package com.fairtix.queue.application;

import com.fairtix.audit.application.AuditService;
import com.fairtix.common.TransactionLock;
import com.fairtix.events.application.EventSaleGuard;
import com.fairtix.events.domain.Event;
import com.fairtix.events.infrastructure.EventRepository;
import com.fairtix.fraud.application.RiskScoringService;
import com.fairtix.fraud.application.UserFlaggedForAbuseException;
import com.fairtix.fraud.domain.RiskTier;
import com.fairtix.inventory.domain.Seat;
import com.fairtix.inventory.domain.SeatStatus;
import com.fairtix.inventory.infrastructure.SeatRepository;
import com.fairtix.queue.domain.QueueEntry;
import com.fairtix.queue.domain.QueueStatus;
import com.fairtix.queue.infrastructure.QueueRepository;
import com.fairtix.tickets.application.PurchaseCapGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QueueServiceTest {

    private static final UUID EVENT_ID = UUID.randomUUID();
    private static final UUID USER_ID = UUID.randomUUID();

    private QueueRepository queueRepository;
    private EventRepository eventRepository;
    private SeatRepository seatRepository;
    private PurchaseCapGuard purchaseCapGuard;
    private RedissonClient redissonClient;
    private AuditService auditService;
    private RiskScoringService riskScoringService;
    private TransactionLock transactionLock;
    private EventSaleGuard eventSaleGuard;
    private QueueService queueService;

    @BeforeEach
    void setUp() {
        queueRepository = mock(QueueRepository.class);
        eventRepository = mock(EventRepository.class);
        seatRepository = mock(SeatRepository.class);
        purchaseCapGuard = mock(PurchaseCapGuard.class);
        redissonClient = mock(RedissonClient.class);
        auditService = mock(AuditService.class);
        riskScoringService = mock(RiskScoringService.class);
        transactionLock = mock(TransactionLock.class);
        eventSaleGuard = mock(EventSaleGuard.class);
        queueService = new QueueService(queueRepository, eventRepository, seatRepository,
                purchaseCapGuard, redissonClient, auditService, riskScoringService,
                transactionLock, eventSaleGuard);
        ReflectionTestUtils.setField(queueService, "admissionWindowMinutes", 15);
        ReflectionTestUtils.setField(queueService, "maxAdmissionBatch", 50);
    }

    private Event queueEvent(Integer maxTicketsPerUser) {
        Event event = mock(Event.class);
        when(event.isQueueRequired()).thenReturn(true);
        when(event.getMaxTicketsPerUser()).thenReturn(maxTicketsPerUser);
        when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(event));
        return event;
    }

    private QueueEntry entryWithStatus(QueueStatus status, Instant expiresAt) {
        QueueEntry entry = new QueueEntry(EVENT_ID, USER_ID, "token", 1);
        switch (status) {
            case ADMITTED -> entry.admit(expiresAt);
            case COMPLETED -> {
                entry.admit(expiresAt);
                entry.complete();
            }
            case EXPIRED -> entry.expire();
            default -> { }
        }
        return entry;
    }

    // ── joinQueue guards ─────────────────────────────────────────────────

    @Test
    void joinQueue_nonQueueEvent_isRejected() {
        Event event = mock(Event.class);
        when(event.isQueueRequired()).thenReturn(false);
        when(eventRepository.findById(EVENT_ID)).thenReturn(Optional.of(event));

        assertThatThrownBy(() -> queueService.joinQueue(EVENT_ID, USER_ID))
                .isInstanceOf(IllegalArgumentException.class);

        verify(queueRepository, never()).saveAndFlush(any());
    }

    @Test
    void joinQueue_criticalTierUser_isRejected() {
        queueEvent(null);
        when(riskScoringService.getTier(USER_ID)).thenReturn(RiskTier.CRITICAL);

        assertThatThrownBy(() -> queueService.joinQueue(EVENT_ID, USER_ID))
                .isInstanceOf(UserFlaggedForAbuseException.class);

        verify(queueRepository, never()).saveAndFlush(any());
    }

    @Test
    void joinQueue_userAtMaxTickets_isRejected() {
        queueEvent(2);
        when(riskScoringService.getTier(USER_ID)).thenReturn(RiskTier.LOW);
        when(purchaseCapGuard.activeTickets(USER_ID, EVENT_ID)).thenReturn(2L);

        assertThatThrownBy(() -> queueService.joinQueue(EVENT_ID, USER_ID))
                .isInstanceOf(QueueConflictException.class);

        verify(queueRepository, never()).saveAndFlush(any());
    }

    // ── reinstateAfterHoldRelease ────────────────────────────────────────

    @Test
    void reinstate_completedEntryWithOpenWindow_restoresAdmitted() {
        Instant expiresAt = Instant.now().plus(10, ChronoUnit.MINUTES);
        QueueEntry entry = entryWithStatus(QueueStatus.COMPLETED, expiresAt);
        when(queueRepository.findByEventIdAndUserId(EVENT_ID, USER_ID)).thenReturn(Optional.of(entry));

        queueService.reinstateAfterHoldRelease(EVENT_ID, USER_ID);

        assertThat(entry.getStatus()).isEqualTo(QueueStatus.ADMITTED);
        assertThat(entry.getExpiresAt()).isEqualTo(expiresAt);
        verify(queueRepository).save(entry);
    }

    @Test
    void reinstate_completedEntryWithPassedWindow_expires() {
        QueueEntry entry = entryWithStatus(QueueStatus.COMPLETED, Instant.now().minus(1, ChronoUnit.MINUTES));
        when(queueRepository.findByEventIdAndUserId(EVENT_ID, USER_ID)).thenReturn(Optional.of(entry));

        queueService.reinstateAfterHoldRelease(EVENT_ID, USER_ID);

        assertThat(entry.getStatus()).isEqualTo(QueueStatus.EXPIRED);
        verify(queueRepository).save(entry);
    }

    @Test
    void reinstate_nonCompletedEntry_isIgnored() {
        QueueEntry entry = entryWithStatus(QueueStatus.ADMITTED, Instant.now().plus(10, ChronoUnit.MINUTES));
        when(queueRepository.findByEventIdAndUserId(EVENT_ID, USER_ID)).thenReturn(Optional.of(entry));

        queueService.reinstateAfterHoldRelease(EVENT_ID, USER_ID);

        assertThat(entry.getStatus()).isEqualTo(QueueStatus.ADMITTED);
        verify(queueRepository, never()).save(any());
    }

    // ── leaveQueue ───────────────────────────────────────────────────────

    @Test
    void leaveQueue_expiredEntry_writesNoAudit() {
        QueueEntry entry = entryWithStatus(QueueStatus.EXPIRED, null);
        when(queueRepository.findByEventIdAndUserId(EVENT_ID, USER_ID)).thenReturn(Optional.of(entry));

        queueService.leaveQueue(EVENT_ID, USER_ID);

        verifyNoInteractions(auditService);
        verify(queueRepository, never()).save(any());
    }

    // ── admitNextBatch ───────────────────────────────────────────────────

    @Test
    void admitNextBatch_lockNotAcquired_returnsEmptyWithoutReadingSeats() {
        when(transactionLock.tryAcquire("queue-admit:" + EVENT_ID)).thenReturn(false);

        assertThat(queueService.admitNextBatch(EVENT_ID)).isEmpty();

        verifyNoInteractions(seatRepository);
        verifyNoInteractions(auditService);
    }

    @Test
    void admitNextBatch_admitsAvailableMinusAdmitted_whenBelowBatchCap() {
        stubAdmission(10, 4);
        List<QueueEntry> waiting = waitingEntries(6);
        when(queueRepository.findByEventIdAndStatusOrderByPositionAsc(
                org.mockito.ArgumentMatchers.eq(EVENT_ID), org.mockito.ArgumentMatchers.eq(QueueStatus.WAITING),
                any(Pageable.class))).thenReturn(waiting);

        List<QueueEntry> admitted = queueService.admitNextBatch(EVENT_ID);

        assertThat(admitted).hasSize(6).allMatch(e -> e.getStatus() == QueueStatus.ADMITTED);
        org.mockito.ArgumentCaptor<Pageable> page = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(queueRepository).findByEventIdAndStatusOrderByPositionAsc(
                org.mockito.ArgumentMatchers.eq(EVENT_ID), org.mockito.ArgumentMatchers.eq(QueueStatus.WAITING),
                page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(6);
        verify(auditService).logInCurrentTransaction(
                org.mockito.ArgumentMatchers.any(UUID.class), org.mockito.ArgumentMatchers.eq("QUEUE_ADMITTED"),
                org.mockito.ArgumentMatchers.eq("QUEUE"), org.mockito.ArgumentMatchers.eq(EVENT_ID),
                org.mockito.ArgumentMatchers.eq("count=6"));
    }

    @Test
    void admitNextBatch_capsAtMaxAdmissionBatch() {
        ReflectionTestUtils.setField(queueService, "maxAdmissionBatch", 5);
        stubAdmission(100, 0);
        when(queueRepository.findByEventIdAndStatusOrderByPositionAsc(
                org.mockito.ArgumentMatchers.eq(EVENT_ID), org.mockito.ArgumentMatchers.eq(QueueStatus.WAITING),
                any(Pageable.class))).thenReturn(waitingEntries(5));

        queueService.admitNextBatch(EVENT_ID);

        org.mockito.ArgumentCaptor<Pageable> page = org.mockito.ArgumentCaptor.forClass(Pageable.class);
        verify(queueRepository).findByEventIdAndStatusOrderByPositionAsc(
                org.mockito.ArgumentMatchers.eq(EVENT_ID), org.mockito.ArgumentMatchers.eq(QueueStatus.WAITING),
                page.capture());
        assertThat(page.getValue().getPageSize()).isEqualTo(5);
    }

    @Test
    void admitNextBatch_noFreeSeats_admitsNobody() {
        stubAdmission(3, 3);

        assertThat(queueService.admitNextBatch(EVENT_ID)).isEmpty();

        verify(queueRepository, never()).saveAll(any());
        verifyNoInteractions(auditService);
    }

    private void stubAdmission(int availableSeats, long admitted) {
        when(transactionLock.tryAcquire(anyString())).thenReturn(true);
        List<Seat> seats = Collections.nCopies(availableSeats, mock(Seat.class));
        when(seatRepository.findByEvent_IdAndStatus(EVENT_ID, SeatStatus.AVAILABLE)).thenReturn(seats);
        when(queueRepository.countByEventIdAndStatus(EVENT_ID, QueueStatus.ADMITTED)).thenReturn(admitted);
    }

    private List<QueueEntry> waitingEntries(int count) {
        List<QueueEntry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            entries.add(new QueueEntry(EVENT_ID, UUID.randomUUID(), "t" + i, i + 1));
        }
        return entries;
    }
}
