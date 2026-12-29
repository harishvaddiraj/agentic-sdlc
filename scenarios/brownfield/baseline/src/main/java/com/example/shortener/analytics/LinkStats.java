package com.example.shortener.analytics;

import java.time.LocalDate;
import java.util.List;

public record LinkStats(String code, long totalClicks, List<DailyClicks> last7Days, List<ReferrerClicks> topReferrers) {

    public record DailyClicks(LocalDate date, long clicks) {}

    public record ReferrerClicks(String host, long clicks) {}
}
