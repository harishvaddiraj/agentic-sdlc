package com.example.shortener.link;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** ttl bounds how long another instance may keep serving a link that was switched off here. */
@ConfigurationProperties("shortener.cache")
public record LinkCacheProperties(@DefaultValue("30s") Duration ttl, @DefaultValue("10000") int maxEntries) {}
