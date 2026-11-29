package com.fairtix.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RedissonClient;
import org.redisson.api.RateType;
import org.redisson.client.RedisException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;


/**
 * Unit tests for RateLimitService to verify that rate limiting is enforced correctly
 * for different endpoint types. Uses Mockito to mock Redisson rate limiter behavior.
 */
public class RateLimitServiceTest {

    private RedissonClient redissonClient;
    private RRateLimiter rateLimiter;
    private RateLimitService rateLimitService;

    @BeforeEach
    public void setUp() {
        redissonClient = mock(RedissonClient.class);
        rateLimiter = mock(RRateLimiter.class);
        when(redissonClient.getRateLimiter(anyString())).thenReturn(rateLimiter);
        rateLimitService = new RateLimitService(redissonClient);
        // Inject @Value defaults
        ReflectionTestUtils.setField(rateLimitService, "authLimit", 10);
        ReflectionTestUtils.setField(rateLimitService, "ordersLimit", 20);
        ReflectionTestUtils.setField(rateLimitService, "seatsLimit", 60);
        ReflectionTestUtils.setField(rateLimitService, "defaultLimit", 100);
        ReflectionTestUtils.setField(rateLimitService, "webhooksLimit", 1000);
    }

    @ParameterizedTest(name = "{0} → limit {1}")
    @CsvSource({
        "/api/auth/login,           10",
        "/auth/register,            10",
        "/api/admin/users/promote,  20",
        "/api/payments/checkout,    20",
        "/api/events/456/holds,     20",
        "/api/orders/create,        20",
        "/api/holds/abc,            20",
        "/api/events/789/seats,     60",
        "/api/inventory/list,       60",
        "/api/events,               100",
        "/api/other,                100",
    })
    public void isAllowed_enforcesLimitForEndpoint(String url, int limit) {
        Boolean[] answers = new Boolean[limit + 1];
        Arrays.fill(answers, 0, limit, Boolean.TRUE);
        answers[limit] = Boolean.FALSE;
        Boolean[] rest = Arrays.copyOfRange(answers, 1, answers.length);

        when(rateLimiter.isExists()).thenReturn(false);
        when(rateLimiter.trySetRate(eq(RateType.OVERALL), eq((long) limit), eq(Duration.ofMinutes(1)))).thenReturn(true);
        when(rateLimiter.tryAcquire(1)).thenReturn(answers[0], rest);

        for (int i = 0; i < limit; i++) {
            assertTrue(rateLimitService.isAllowed("1.2.3.4", url));
        }
        assertFalse(rateLimitService.isAllowed("1.2.3.4", url));
    }

    @Test
    public void testRateLimitByUserIdAndIp() {
        String userKey = "user:11111111-1111-1111-1111-111111111111";
        String ipKey = "ip:1.2.3.4";
        String url = "/api/events";

        when(rateLimiter.isExists()).thenReturn(false);
        when(rateLimiter.trySetRate(any(), anyLong(), any(Duration.class))).thenReturn(true);
        when(rateLimiter.tryAcquire(1)).thenReturn(true, false);
        assertTrue(rateLimitService.isAllowed(userKey, url));
        assertFalse(rateLimitService.isAllowed(userKey, url));

        when(rateLimiter.isExists()).thenReturn(false);
        when(rateLimiter.trySetRate(any(), anyLong(), any(Duration.class))).thenReturn(true);
        when(rateLimiter.tryAcquire(1)).thenReturn(true, false);
        assertTrue(rateLimitService.isAllowed(ipKey, url));
        assertFalse(rateLimitService.isAllowed(ipKey, url));
    }

    /**
     * The keys expire, so a limiter that existed at isExists() can be gone by
     * tryAcquire(), which then throws "RateLimiter is not initialized" (a 503 on the
     * credential endpoints). trySetRate is set-if-absent: call it every time.
     * Review round 2 on #263.
     */
    @Test
    public void isAllowed_initialisesTheRateEvenWhenTheLimiterExists() {
        when(rateLimiter.isExists()).thenReturn(true);
        when(rateLimiter.tryAcquire(1)).thenReturn(true);

        rateLimitService.isAllowed("ip:1.2.3.4", "/auth/login");

        verify(rateLimiter).trySetRate(RateType.OVERALL, 10L, Duration.ofMinutes(1));
    }

    /**
     * The key can still lapse in the round trip between trySetRate (a no-op while the
     * key exists) and tryAcquire. Re-initialise and retry once rather than fail the
     * request (a 503 on the credential endpoints). Review round 3 on #263.
     */
    @Test
    public void isAllowed_retriesOnceWhenTheLimiterExpiredMidCall() {
        when(rateLimiter.tryAcquire(1))
            .thenThrow(new RedisException("ERR user_script:1: RateLimiter is not initialized"))
            .thenReturn(true);

        assertTrue(rateLimitService.isAllowed("ip:1.2.3.4", "/auth/login"));
        verify(rateLimiter, times(2)).trySetRate(RateType.OVERALL, 10L, Duration.ofMinutes(1));
    }

    @Test
    public void isAllowed_doesNotRetryOtherRedisErrors() {
        when(rateLimiter.tryAcquire(1)).thenThrow(new RedisException("connection refused"));

        assertThrows(RedisException.class, () -> rateLimitService.isAllowed("ip:1.2.3.4", "/auth/login"));
        verify(rateLimiter, times(1)).tryAcquire(1);
    }

    /**
     * The SPA signs the user out on any failed refresh, and after the 15-minute access
     * cookie expires refresh is keyed by IP, so the 10/min auth tier would sign out the
     * 11th user behind a NAT. Refresh takes a high-entropy cookie: default tier.
     */
    @Test
    public void refresh_getsTheDefaultTier() {
        assertEquals(100, rateLimitService.resolveLimit("/auth/refresh"));
    }

    /**
     * The SPA calls /auth/me on every page load and treats any failure as signed out, so
     * at 10/min a user loading an 11th page in a minute (tabs, refreshes, or users behind
     * one NAT before sign-in) looked signed out. A 429 on /auth/logout would leave the
     * cookies in place. Neither takes a guessable credential: default tier.
     */
    @ParameterizedTest(name = "{0} → default tier")
    @CsvSource({
        "/auth/me",
        "/auth/logout",
    })
    public void sessionEndpoints_getTheDefaultTier(String url) {
        assertEquals(100, rateLimitService.resolveLimit(url));
    }

    /** Exact paths only: anything else under /auth stays on the auth tier. */
    @Test
    public void otherAuthPaths_stayOnTheAuthTier() {
        assertEquals(10, rateLimitService.resolveLimit("/auth/me/"));
        assertEquals(10, rateLimitService.resolveLimit("/auth/meta"));
        assertEquals(10, rateLimitService.resolveLimit("/auth/login"));
        assertEquals(10, rateLimitService.resolveLimit("/auth/step-up/verify"));
    }

    /**
     * Stripe sends no cookie, so webhook requests are keyed by IP, and a handful of Stripe
     * IPs carry every event for the platform and all connected accounts. At the default
     * 100/min a busy on-sale gets 429s, and Stripe's retries back off for hours.
     */
    @ParameterizedTest(name = "{0} → webhook tier")
    @CsvSource({
        "/api/webhooks/stripe",
        "/api/webhooks/stripe-connect",
    })
    public void webhooks_getTheirOwnTier(String url) {
        assertEquals(1000, rateLimitService.resolveLimit(url));
    }

    /** Only the two Stripe endpoints: a future route under the prefix gets the default. */
    @Test
    public void otherWebhookPaths_getTheDefaultTier() {
        assertEquals(100, rateLimitService.resolveLimit("/api/webhooks/other"));
        assertEquals(100, rateLimitService.resolveLimit("/api/webhooks/stripe/"));
    }

    /**
     * trySetRate is set-if-absent and every request renews the key's TTL, so a busy bucket
     * would keep its old rate forever after a tier changes. The limit is in the key, so a
     * new limit starts a new bucket.
     */
    @Test
    public void limiterKey_changesWhenTheLimitChanges() {
        rateLimitService.isAllowed("ip:1.2.3.4", "/api/webhooks/stripe");
        ReflectionTestUtils.setField(rateLimitService, "webhooksLimit", 2000);
        rateLimitService.isAllowed("ip:1.2.3.4", "/api/webhooks/stripe");

        verify(redissonClient).getRateLimiter("rate_limit:ip:1.2.3.4:/api/webhooks/stripe:limit=1000");
        verify(redissonClient).getRateLimiter("rate_limit:ip:1.2.3.4:/api/webhooks/stripe:limit=2000");
    }

    @Test
    public void testResolveLimitCoversAllEndpointCategories() {
        assertEquals(10, rateLimitService.resolveLimit("/api/auth/login"));
        assertEquals(10, rateLimitService.resolveLimit("/auth/register"));
        assertEquals(20, rateLimitService.resolveLimit("/api/payments/checkout"));
        assertEquals(20, rateLimitService.resolveLimit("/api/orders"));
        assertEquals(20, rateLimitService.resolveLimit("/api/admin/users"));
        assertEquals(20, rateLimitService.resolveLimit("/api/events/{id}/holds"));
        assertEquals(60, rateLimitService.resolveLimit("/api/events/{id}/seats"));
        assertEquals(60, rateLimitService.resolveLimit("/api/inventory/list"));
        assertEquals(100, rateLimitService.resolveLimit("/api/events"));
        assertEquals(100, rateLimitService.resolveLimit("/api/tickets"));
        assertEquals(100, rateLimitService.resolveLimit("/api/analytics/dashboard"));
    }
}
