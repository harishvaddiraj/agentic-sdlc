package com.example.shortener.analytics;

import com.example.shortener.analytics.LinkStats.DailyClicks;
import com.example.shortener.analytics.LinkStats.ReferrerClicks;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ClickRepository {
    private final JdbcClient jdbc;

    public ClickRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(String code, Instant at, String referrerHost) {
        jdbc.sql("INSERT INTO click_events (code, clicked_at, referrer_host) VALUES (?, ?, ?)")
                .params(code, at.atOffset(ZoneOffset.UTC), referrerHost)
                .update();
    }

    public List<DailyClicks> dailySince(String code, Instant since) {
        return jdbc.sql("""
                        SELECT CAST(clicked_at AT TIME ZONE 'UTC' AS DATE) AS click_day, COUNT(*) AS clicks
                        FROM click_events WHERE code = ? AND clicked_at >= ?
                        GROUP BY click_day ORDER BY click_day""")
                .params(code, since.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> new DailyClicks(rs.getObject("click_day", LocalDate.class), rs.getLong("clicks")))
                .list();
    }

    public List<ReferrerClicks> topReferrers(String code, int limit) {
        return jdbc.sql("""
                        SELECT referrer_host, COUNT(*) AS clicks FROM click_events
                        WHERE code = ? AND referrer_host IS NOT NULL
                        GROUP BY referrer_host ORDER BY clicks DESC, referrer_host LIMIT ?""")
                .params(code, limit)
                .query((rs, row) -> new ReferrerClicks(rs.getString("referrer_host"), rs.getLong("clicks")))
                .list();
    }
}
