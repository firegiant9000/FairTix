package com.fairtix.holds.scheduler;

import com.fairtix.holds.application.EventHoldService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HoldReleaseSchedulerTest {

    private static final UUID SYSTEM_USER = UUID.fromString("00000000-0000-0000-0000-000000000000");

    @Mock private EventHoldService holds;
    @InjectMocks private HoldReleaseScheduler scheduler;

    @Test
    void run_releasesDueHoldsAsSystemUserWithCurrentTime() {
        ArgumentCaptor<Instant> nowCaptor = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<UUID> userCaptor = ArgumentCaptor.forClass(UUID.class);
        when(holds.releaseDueHolds(any(Instant.class), any(UUID.class))).thenReturn(2);

        Instant before = Instant.now();
        scheduler.run();
        Instant after = Instant.now();

        verify(holds).releaseDueHolds(nowCaptor.capture(), userCaptor.capture());
        assertThat(nowCaptor.getValue()).isBetween(before, after);
        assertThat(userCaptor.getValue()).isEqualTo(SYSTEM_USER);
    }

    @Test
    void run_doesNotThrowWhenNothingReleased() {
        when(holds.releaseDueHolds(any(Instant.class), any(UUID.class))).thenReturn(0);

        assertThatCode(() -> scheduler.run()).doesNotThrowAnyException();
    }

    @Test
    void run_swallowsRuntimeExceptionFromService() {
        when(holds.releaseDueHolds(any(Instant.class), any(UUID.class)))
            .thenThrow(new RuntimeException("db down"));

        assertThatCode(() -> scheduler.run()).doesNotThrowAnyException();
    }
}
