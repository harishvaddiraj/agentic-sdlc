package com.example.shortener.link;

import java.time.Instant;

public record Link(String code, String targetUrl, Instant createdAt, Instant expiresAt, long clickCount) {

    public boolean isExpired(Instant now) {
        return expiresAt != null && !now.isBefore(expiresAt);
    }
}
