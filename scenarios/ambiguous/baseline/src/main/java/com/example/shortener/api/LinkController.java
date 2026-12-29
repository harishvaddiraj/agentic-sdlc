package com.example.shortener.api;

import com.example.shortener.analytics.LinkStats;
import com.example.shortener.analytics.StatsService;
import com.example.shortener.config.ShortenerProperties;
import com.example.shortener.link.Link;
import com.example.shortener.link.LinkService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/links")
public class LinkController {
    public record CreateLinkRequest(@NotBlank @Size(max = 2048) String url, Instant expiresAt, String alias) {}

    public record LinkResponse(String code, String shortUrl, String url, Instant createdAt, Instant expiresAt,
                               boolean active) {}

    private final LinkService links;
    private final StatsService stats;
    private final URI baseUrl;

    public LinkController(LinkService links, StatsService stats, ShortenerProperties properties) {
        this.links = links;
        this.stats = stats;
        this.baseUrl = properties.baseUrl();
    }

    @PostMapping
    public ResponseEntity<LinkResponse> create(@Valid @RequestBody CreateLinkRequest request) {
        LinkResponse body = response(links.create(request.url(), request.expiresAt(), request.alias()));
        return ResponseEntity.created(URI.create(body.shortUrl())).body(body);
    }

    @GetMapping("/{code}")
    public LinkResponse get(@PathVariable String code) {
        return response(links.get(code));
    }

    /** Stops the redirect but keeps the link and its statistics. */
    @DeleteMapping("/{code}")
    public ResponseEntity<Void> deactivate(@PathVariable String code) {
        links.deactivate(code);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/{code}/stats")
    public LinkStats stats(@PathVariable String code) {
        return stats.stats(code);
    }

    private LinkResponse response(Link link) {
        return new LinkResponse(link.code(), baseUrl.resolve("/" + link.code()).toString(), link.targetUrl(),
                link.createdAt(), link.expiresAt(), link.active());
    }
}
