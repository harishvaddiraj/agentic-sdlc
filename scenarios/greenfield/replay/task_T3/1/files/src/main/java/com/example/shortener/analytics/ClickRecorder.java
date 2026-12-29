package com.example.shortener.analytics;

import com.example.shortener.link.LinkRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Best-effort by design: a visitor's redirect must succeed even if analytics storage fails. */
@Component
public class ClickRecorder {
    private static final Logger log = LoggerFactory.getLogger(ClickRecorder.class);

    private final ClickRepository clicks;
    private final LinkRepository links;
    private final TransactionTemplate tx;
    private final MeterRegistry meters;
    private final Clock clock;

    public ClickRecorder(ClickRepository clicks, LinkRepository links, TransactionTemplate tx,
                         MeterRegistry meters, Clock clock) {
        this.clicks = clicks;
        this.links = links;
        this.tx = tx;
        this.meters = meters;
        this.clock = clock;
    }

    public void record(String code, String referrer) {
        try {
            tx.executeWithoutResult(status -> {
                clicks.insert(code, clock.instant(), host(referrer));
                long current = links.find(code).orElseThrow().clickCount();
                links.setClickCount(code, current + 1);
            });
        } catch (RuntimeException e) {
            meters.counter("shortener.clicks.dropped").increment();
            log.warn("Click on {} was not recorded: {}", code, e.toString());
        }
    }

    /** Keeps only the host. Full referrers can carry personal data in the path or query. */
    static String host(String referrer) {
        if (referrer == null || referrer.length() > 2048) {
            return null;
        }
        try {
            String host = URI.create(referrer).getHost();
            return host == null || host.length() > 255 ? null : host.toLowerCase();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
