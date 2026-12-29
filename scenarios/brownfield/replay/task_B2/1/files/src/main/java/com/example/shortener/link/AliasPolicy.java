package com.example.shortener.link;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Aliases share the root path with the service's own routes, so those names are reserved. */
@Component
public class AliasPolicy {
    private static final Pattern FORMAT = Pattern.compile("[A-Za-z0-9_-]{4,32}");
    private static final Set<String> RESERVED = Set.of("actuator", "admin", "error", "health", "login", "metrics", "stats");

    public String requireValid(String alias) {
        if (!FORMAT.matcher(alias).matches()) {
            throw new InvalidAliasException("alias must be 4 to 32 letters, digits, '-' or '_'");
        }
        if (RESERVED.contains(alias.toLowerCase(Locale.ROOT))) {
            throw new InvalidAliasException("alias is reserved");
        }
        return alias;
    }
}
