package com.example.shortener.safety;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Checked at creation and again at every redirect, so a new rule also covers existing links. */
@Component
public class DestinationPolicy {
    private final Set<String> blocked;
    private final Counter refusals;

    public DestinationPolicy(SafetyProperties properties, MeterRegistry meters) {
        this.refusals = meters.counter("shortener.destinations.refused");
        this.blocked = properties.blockedDomains().stream().map(DestinationPolicy::normalize)
                .filter(d -> !d.isEmpty()).collect(Collectors.toUnmodifiableSet());
    }

    public void requireAllowed(String url) {
        String host = normalize(URI.create(url).getHost());
        // Compare whole labels: blocking "bad.com" covers "x.bad.com" but not "notbad.com".
        for (String domain = host; ; domain = domain.substring(domain.indexOf('.') + 1)) {
            if (blocked.contains(domain)) {
                refusals.increment();
                throw new BlockedDestinationException();
            }
            if (domain.indexOf('.') < 0) {
                return;
            }
        }
    }

    private static String normalize(String host) {
        String h = host.strip().toLowerCase(Locale.ROOT);
        return h.endsWith(".") ? h.substring(0, h.length() - 1) : h;
    }
}
