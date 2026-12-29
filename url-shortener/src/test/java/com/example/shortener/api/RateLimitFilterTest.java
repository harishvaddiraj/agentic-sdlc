package com.example.shortener.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.shortener.config.ShortenerProperties;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RateLimitFilterTest {
    private Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

    @Test
    void limitsEachClientPerWindow() {
        Clock moving = new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return clock.instant(); }
        };
        var filter = new RateLimitFilter(new ShortenerProperties("key", URI.create("https://sho.rt"), 7, 2), moving);
        assertThat(filter.tryAcquire("a")).isTrue();
        assertThat(filter.tryAcquire("a")).isTrue();
        assertThat(filter.tryAcquire("a")).isFalse();
        assertThat(filter.tryAcquire("b")).isTrue();
        clock = Clock.offset(clock, Duration.ofMinutes(1));
        assertThat(filter.tryAcquire("a")).isTrue();
    }

    @Test
    void refusesCreatesOverTheLimitButNeverRedirects() throws Exception {
        var filter = new RateLimitFilter(new ShortenerProperties("key", URI.create("https://sho.rt"), 7, 1), clock);
        assertThat(send(filter, "POST", "/api/links").getStatus()).isEqualTo(200);
        MockHttpServletResponse refused = send(filter, "POST", "/api/links");
        assertThat(refused.getStatus()).isEqualTo(429);
        assertThat(refused.getHeader("Retry-After")).isEqualTo("60");
        assertThat(send(filter, "GET", "/abc1234").getStatus()).isEqualTo(200);
    }

    private static MockHttpServletResponse send(RateLimitFilter filter, String method, String path) throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest(method, path), response, new MockFilterChain());
        return response;
    }
}
