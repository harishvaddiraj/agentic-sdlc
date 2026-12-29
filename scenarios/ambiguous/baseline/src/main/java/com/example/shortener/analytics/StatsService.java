package com.example.shortener.analytics;

import com.example.shortener.link.Link;
import com.example.shortener.link.LinkService;
import java.time.Clock;
import java.time.Duration;
import org.springframework.stereotype.Service;

@Service
public class StatsService {
    private static final int TOP_REFERRERS = 5;

    private final LinkService links;
    private final ClickRepository clicks;
    private final Clock clock;

    public StatsService(LinkService links, ClickRepository clicks, Clock clock) {
        this.links = links;
        this.clicks = clicks;
        this.clock = clock;
    }

    public LinkStats stats(String code) {
        Link link = links.get(code);
        return new LinkStats(code, link.clickCount(), clicks.dailySince(code, clock.instant().minus(Duration.ofDays(7))),
                clicks.topReferrers(code, TOP_REFERRERS));
    }
}
