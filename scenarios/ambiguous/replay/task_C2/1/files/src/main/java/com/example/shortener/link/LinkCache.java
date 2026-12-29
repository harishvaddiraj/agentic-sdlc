package com.example.shortener.link;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * Loads happen under the key's lock. An eviction therefore waits for a load already in progress and then
 * removes its result, so a value read just before a change cannot be left behind.
 */
@Component
public class LinkCache {
    private record Entry(Link link, Instant staleAt) {}

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final LinkCacheProperties properties;
    private final Clock clock;

    public LinkCache(LinkCacheProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    /** Unknown codes are not cached, so guessing codes cannot fill the cache. */
    public Optional<Link> get(String code, Function<String, Optional<Link>> loader) {
        Instant now = clock.instant();
        Entry hit = entries.get(code);
        if (hit != null && now.isBefore(hit.staleAt())) {
            return Optional.of(hit.link());
        }
        makeRoom(now);
        Entry loaded = entries.compute(code, (key, current) -> current != null && now.isBefore(current.staleAt())
                ? current
                : loader.apply(key).map(link -> new Entry(link, now.plus(properties.ttl()))).orElse(null));
        return Optional.ofNullable(loaded).map(Entry::link);
    }

    /** Call after the change is committed. */
    public void evict(String code) {
        entries.remove(code);
    }

    private void makeRoom(Instant now) {
        if (entries.size() < properties.maxEntries()) {
            return;
        }
        entries.values().removeIf(e -> !now.isBefore(e.staleAt()));
        if (entries.size() >= properties.maxEntries()) {
            // Full of live entries: starting over is crude, but bounded and always correct.
            entries.clear();
        }
    }
}
