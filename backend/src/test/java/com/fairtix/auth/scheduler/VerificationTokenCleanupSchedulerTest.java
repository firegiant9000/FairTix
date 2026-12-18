package com.fairtix.auth.scheduler;

import com.fairtix.auth.infrastructure.EmailVerificationTokenRepository;
import com.fairtix.auth.infrastructure.PasswordResetTokenRepository;
import com.fairtix.auth.infrastructure.RefreshTokenRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class VerificationTokenCleanupSchedulerTest {

    private static final String REQUEST_ID = "requestId";

    @Mock
    private EmailVerificationTokenRepository verificationTokenRepository;

    @Mock
    private PasswordResetTokenRepository passwordResetTokenRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @InjectMocks
    private VerificationTokenCleanupScheduler scheduler;

    @BeforeEach
    void setUp() {
        MDC.clear();
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void cleanUpExpiredTokens_usesSameOneHourCutoffForAllRepositories() {
        ArgumentCaptor<Instant> verificationCaptor = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> resetCaptor = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> refreshCaptor = ArgumentCaptor.forClass(Instant.class);

        Instant before = Instant.now().minus(1, ChronoUnit.HOURS);
        scheduler.cleanUpExpiredTokens();
        Instant after = Instant.now().minus(1, ChronoUnit.HOURS);

        verify(verificationTokenRepository).deleteExpiredBefore(verificationCaptor.capture());
        verify(passwordResetTokenRepository).deleteExpiredBefore(resetCaptor.capture());
        verify(refreshTokenRepository).deleteExpiredBefore(refreshCaptor.capture());

        Instant cutoff = verificationCaptor.getValue();
        assertThat(resetCaptor.getValue()).isEqualTo(cutoff);
        assertThat(refreshCaptor.getValue()).isEqualTo(cutoff);
        assertThat(cutoff).isBetween(before, after);
    }

    @Test
    void cleanUpExpiredTokens_clearsRequestIdAfterNormalRun() {
        scheduler.cleanUpExpiredTokens();

        assertThat(MDC.get(REQUEST_ID)).isNull();
    }

    @Test
    void cleanUpExpiredTokens_clearsRequestIdAndPropagatesWhenRepositoryThrows() {
        doThrow(new RuntimeException("db down"))
                .when(passwordResetTokenRepository).deleteExpiredBefore(any(Instant.class));

        assertThatThrownBy(() -> scheduler.cleanUpExpiredTokens())
                .isInstanceOf(RuntimeException.class)
                .hasMessage("db down");

        assertThat(MDC.get(REQUEST_ID)).isNull();
    }
}
