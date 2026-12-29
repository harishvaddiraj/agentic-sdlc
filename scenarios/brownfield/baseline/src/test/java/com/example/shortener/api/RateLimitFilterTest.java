package com.example.shortener.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.shortener.config.ShortenerProperties;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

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
}
