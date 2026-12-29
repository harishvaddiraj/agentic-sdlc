package com.example.shortener.safety;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Each blocked domain also covers its subdomains. */
@ConfigurationProperties("shortener.safety")
public record SafetyProperties(@DefaultValue List<String> blockedDomains) {}
