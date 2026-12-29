package com.example.shortener.link;

import com.example.shortener.safety.DestinationPolicy;
import java.time.Clock;
import java.time.Instant;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class LinkService {
    private static final int MAX_CODE_ATTEMPTS = 5;

    private final LinkRepository links;
    private final UrlValidator validator;
    private final AliasPolicy aliases;
    private final CodeGenerator codes;
    private final DestinationPolicy destinations;
    private final LinkCache cache;
    private final Clock clock;

    public LinkService(LinkRepository links, UrlValidator validator, AliasPolicy aliases,
                       CodeGenerator codes, DestinationPolicy destinations, LinkCache cache, Clock clock) {
        this.links = links;
        this.validator = validator;
        this.aliases = aliases;
        this.codes = codes;
        this.destinations = destinations;
        this.cache = cache;
        this.clock = clock;
    }

    /** Uses the alias as the code if one is given, otherwise allocates a random code. */
    public Link create(String url, Instant expiresAt, String alias) {
        String target = validator.requireValid(url);
        destinations.requireAllowed(target);
        Instant now = clock.instant();
        if (expiresAt != null && !expiresAt.isAfter(now)) {
            throw new InvalidUrlException("expiresAt must be in the future");
        }
        if (alias != null) {
            return createWithAlias(new Link(aliases.requireValid(alias), target, now, expiresAt, 0, true));
        }
        for (int attempt = 0; attempt < MAX_CODE_ATTEMPTS; attempt++) {
            Link link = new Link(codes.next(), target, now, expiresAt, 0, true);
            try {
                links.insert(link);
                return link;
            } catch (DuplicateKeyException collision) {
                // Vanishingly rare; draw another code.
            }
        }
        throw new IllegalStateException("Could not allocate a unique code");
    }

    private Link createWithAlias(Link link) {
        try {
            links.insert(link);
            return link;
        } catch (DuplicateKeyException taken) {
            throw new AliasUnavailableException(link.code());
        }
    }

    public void deactivate(String code) {
        if (!links.deactivate(code)) {
            throw new LinkNotFoundException(code);
        }
        cache.evict(code);
    }

    public Link get(String code) {
        return links.find(code).orElseThrow(() -> new LinkNotFoundException(code));
    }

    /** Returns the link only if it may redirect right now. Cached, so clickCount may be out of date. */
    public Link resolve(String code) {
        Link link = cache.get(code, links::find).orElseThrow(() -> new LinkNotFoundException(code));
        if (!link.canRedirect(clock.instant())) {
            throw new LinkGoneException(code);
        }
        destinations.requireAllowed(link.targetUrl());
        return link;
    }
}
