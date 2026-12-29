package com.example.shortener.link;

import java.time.Clock;
import java.time.Instant;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class LinkService {
    private static final int MAX_CODE_ATTEMPTS = 5;

    private final LinkRepository links;
    private final UrlValidator validator;
    private final CodeGenerator codes;
    private final Clock clock;

    public LinkService(LinkRepository links, UrlValidator validator, CodeGenerator codes, Clock clock) {
        this.links = links;
        this.validator = validator;
        this.codes = codes;
        this.clock = clock;
    }

    public Link create(String url, Instant expiresAt) {
        String target = validator.requireValid(url);
        Instant now = clock.instant();
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new InvalidUrlException("expiresAt must be in the future");
        }
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            Link link = new Link(codes.next(), target, now, expiresAt, 0);
            try {
                links.insert(link);
                return link;
            } catch (DuplicateKeyException collision) {
                // Vanishingly rare; draw another code.
            }
        }
        throw new IllegalStateException("Could not allocate a unique code");
    }

    public Link get(String code) {
        return links.find(code).orElseThrow(() -> new LinkNotFoundException(code));
    }

    /** Returns the link only if it may redirect right now. */
    public Link resolve(String code) {
        Link link = get(code);
        if (link.isExpired(clock.instant())) {
            throw new LinkGoneException(code);
        }
        return link;
    }
}
