package com.example.shortener.api;

import com.example.shortener.analytics.ClickRecorder;
import com.example.shortener.link.Link;
import com.example.shortener.link.LinkService;
import java.net.URI;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RedirectController {
    private final LinkService links;
    private final ClickRecorder clicks;

    public RedirectController(LinkService links, ClickRecorder clicks) {
        this.links = links;
        this.clicks = clicks;
    }

    /** 302 with no-store: a cached or permanent redirect would hide later clicks and outlive expiry. */
    @GetMapping("/{code:[A-Za-z0-9_-]{4,32}}")
    public ResponseEntity<Void> redirect(@PathVariable String code,
                                         @RequestHeader(value = HttpHeaders.REFERER, required = false) String referrer) {
        Link link = links.resolve(code);
        clicks.record(code, referrer);
        return ResponseEntity.status(HttpStatus.FOUND).location(URI.create(link.targetUrl()))
                .cacheControl(CacheControl.noStore()).build();
    }
}
