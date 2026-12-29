package com.example.shortener.api;

import com.example.shortener.config.ShortenerProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Fixed one-minute window per client address, held in this instance's memory. */
@Component
@Order(2)
public class RateLimitFilter extends OncePerRequestFilter {
    private final int limit;
    private final Clock clock;
    private final Map<String, Integer> counts = new HashMap<>();
    private long window;

    public RateLimitFilter(ShortenerProperties properties, Clock clock) {
        this.limit = properties.createsPerMinute();
        this.clock = clock;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !(request.getMethod().equals("POST") && request.getRequestURI().startsWith("/api/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (tryAcquire(request.getRemoteAddr())) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(429);
        response.setHeader("Retry-After", "60");
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"status\":429,\"title\":\"Too Many Requests\"}");
    }

    synchronized boolean tryAcquire(String client) {
        long now = clock.millis() / 60_000;
        if (now != window) {
            // Dropping the whole map each minute also bounds its memory.
            counts.clear();
            window = now;
        }
        return counts.merge(client, 1, Integer::sum) <= limit;
    }
}
