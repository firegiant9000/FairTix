package com.fairtix.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * {@link RequestLoggingFilter} puts a fresh request id into the MDC for the duration of
 * the chain, then restores whatever was there before (or removes the key), including
 * when the chain throws.
 */
class RequestLoggingFilterTest {

  private static final String KEY = "requestId";

  private final RequestLoggingFilter filter = new RequestLoggingFilter();
  private MockHttpServletRequest request;
  private MockHttpServletResponse response;

  @BeforeEach
  void setUp() {
    MDC.clear();
    request = new MockHttpServletRequest("GET", "/api/ping");
    response = new MockHttpServletResponse();
  }

  @AfterEach
  void tearDown() {
    MDC.clear();
  }

  @Test
  void setsUuidRequestIdWhileChainRuns() throws Exception {
    AtomicReference<String> seen = new AtomicReference<>();
    FilterChain chain = (req, res) -> seen.set(MDC.get(KEY));

    filter.doFilter(request, response, chain);

    assertThat(seen.get()).isNotEmpty();
    assertThat(UUID.fromString(seen.get()).toString()).isEqualTo(seen.get());
  }

  @Test
  void removesRequestIdAfterwardsWhenNoPreviousValue() throws Exception {
    filter.doFilter(request, response, (req, res) -> { });

    assertThat(MDC.get(KEY)).isNull();
  }

  @Test
  void restoresPreviousRequestIdAfterwards() throws Exception {
    MDC.put(KEY, "previous-id");
    AtomicReference<String> seen = new AtomicReference<>();
    FilterChain chain = (req, res) -> seen.set(MDC.get(KEY));

    filter.doFilter(request, response, chain);

    assertThat(seen.get()).isNotEqualTo("previous-id");
    assertThat(MDC.get(KEY)).isEqualTo("previous-id");
  }

  @Test
  void cleansUpAndPropagatesWhenChainThrowsServletException() {
    ServletException boom = new ServletException("boom");
    FilterChain chain = (req, res) -> {
      throw boom;
    };

    assertThatThrownBy(() -> filter.doFilter(request, response, chain)).isSameAs(boom);
    assertThat(MDC.get(KEY)).isNull();
  }

  @Test
  void cleansUpAndPropagatesWhenChainThrowsIOException() {
    IOException boom = new IOException("boom");
    FilterChain chain = (req, res) -> {
      throw boom;
    };

    assertThatThrownBy(() -> filter.doFilter(request, response, chain)).isSameAs(boom);
    assertThat(MDC.get(KEY)).isNull();
  }

  @Test
  void restoresPreviousRequestIdWhenChainThrows() {
    MDC.put(KEY, "previous-id");
    FilterChain chain = (req, res) -> {
      throw new ServletException("boom");
    };

    assertThatThrownBy(() -> filter.doFilter(request, response, chain))
        .isInstanceOf(ServletException.class);
    assertThat(MDC.get(KEY)).isEqualTo("previous-id");
  }
}
