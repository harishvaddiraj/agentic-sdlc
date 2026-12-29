package com.example.shortener.link;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LinkRepository {
    private final JdbcClient jdbc;

    public LinkRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Throws DuplicateKeyException if the code is taken; the primary key is the arbiter, not a prior read. */
    public void insert(Link link) {
        jdbc.sql("INSERT INTO links (code, target_url, created_at, expires_at) VALUES (?, ?, ?, ?)")
                .params(link.code(), link.targetUrl(), utc(link.createdAt()), utc(link.expiresAt()))
                .update();
    }

    public Optional<Link> find(String code) {
        return jdbc.sql("SELECT * FROM links WHERE code = ?").param(code).query(LinkRepository::map).optional();
    }

    public void setClickCount(String code, long count) {
        jdbc.sql("UPDATE links SET click_count = ? WHERE code = ?").params(count, code).update();
    }

    private static Link map(ResultSet rs, int row) throws SQLException {
        return new Link(rs.getString("code"), rs.getString("target_url"), instant(rs, "created_at"),
                instant(rs, "expires_at"), rs.getLong("click_count"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
