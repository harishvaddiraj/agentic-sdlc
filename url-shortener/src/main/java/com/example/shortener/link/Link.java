package com.example.shortener.link;

import java.time.Instant;

public record Link(String code, String targetUrl, Instant createdAt, Instant expiresAt, long clickCount, boolean active) {

    public boolean canRedirect(Instant now) {
        return active && (expiresAt == null || now.isBefore(expiresAt));
    }
}
