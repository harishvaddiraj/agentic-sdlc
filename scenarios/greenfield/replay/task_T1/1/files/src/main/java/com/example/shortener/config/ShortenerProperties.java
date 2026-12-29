package com.example.shortener.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Validated at startup, so a missing API key stops the service instead of leaving it open. */
@Validated
@ConfigurationProperties("shortener")
public record ShortenerProperties(
        @NotBlank(message = "set SHORTENER_API_KEY") String apiKey,
        @NotNull URI baseUrl,
        @Min(6) @Max(32) int codeLength,
        @Min(1) int createsPerMinute) {}
