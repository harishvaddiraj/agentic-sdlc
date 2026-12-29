package com.example.shortener.link;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class LinkCacheTest {
    private Instant now = Instant.EPOCH;
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    };
    private final LinkCache cache = new LinkCache(new LinkCacheProperties(Duration.ofSeconds(30), 2), clock);
    private final AtomicInteger loads = new AtomicInteger();
    private final Function<String, Optional<Link>> loader = code -> {
        loads.incrementAndGet();
        return Optional.of(new Link(code, "https://example.com", Instant.EPOCH, null, 0, true));
    };

    @Test
    void readsOnceUntilTheTtlPasses() {
        cache.get("a", loader);
        cache.get("a", loader);
        assertThat(loads).hasValue(1);
        now = now.plusSeconds(30);
        cache.get("a", loader);
        assertThat(loads).hasValue(2);
    }

    @Test
    void doesNotCacheUnknownCodesAndStaysBounded() {
        assertThat(cache.get("none", c -> Optional.empty())).isEmpty();
        for (String code : new String[] {"a", "b", "c", "c"}) {
            cache.get(code, loader);
        }
        assertThat(loads).hasValue(3);
        cache.get("a", loader);
        assertThat(loads).as("a was dropped to make room").hasValue(4);
    }

    @Test
    void evictionDuringALoadLeavesNothingStale() throws Exception {
        var loading = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var load = CompletableFuture.runAsync(() -> cache.get("a", code -> {
            loading.countDown();
            try {
                proceed.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return loader.apply(code);
        }));
        assertThat(loading.await(5, TimeUnit.SECONDS)).isTrue();
        var evict = CompletableFuture.runAsync(() -> cache.evict("a"));
        Thread.sleep(50);
        proceed.countDown();
        CompletableFuture.allOf(load, evict).get(5, TimeUnit.SECONDS);
        cache.get("a", loader);
        assertThat(loads).as("the value loaded before eviction must not be served").hasValue(2);
    }
}
