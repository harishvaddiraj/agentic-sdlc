package com.example.shortener.link;

import com.example.shortener.config.ShortenerProperties;
import java.net.URI;
import java.net.URISyntaxException;
import org.springframework.stereotype.Component;

/** Allow-lists web URLs. Anything else (javascript:, data:, file:) could run or leak in the visitor's browser. */
@Component
public class UrlValidator {
    private static final int MAX_LENGTH = 2048;
    private final String ownHost;

    public UrlValidator(ShortenerProperties properties) {
        this.ownHost = properties.baseUrl().getHost();
    }

    public String requireValid(String url) {
        if (url == null || url.isBlank() || url.length() > MAX_LENGTH) {
            throw new InvalidUrlException("url must be 1 to " + MAX_LENGTH + " characters");
        }
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new InvalidUrlException("url is malformed");
        }
        if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new InvalidUrlException("url must use http or https");
        }
        if (uri.getHost() == null) {
            throw new InvalidUrlException("url must include a host");
        }
        if (uri.getUserInfo() != null) {
            throw new InvalidUrlException("url must not contain credentials");
        }
        if (uri.getHost().equalsIgnoreCase(ownHost)) {
            throw new InvalidUrlException("url must not point back to this service");
        }
        return uri.toString();
    }
}
