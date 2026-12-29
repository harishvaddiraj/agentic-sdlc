package com.example.shortener.link;

import java.net.URI;
import java.net.URISyntaxException;
import org.springframework.stereotype.Component;

@Component
public class UrlValidator {
    private static final int MAX_LENGTH = 2048;

    public String requireValid(String url) {
        if (url == null || url.isBlank() || url.length() > MAX_LENGTH) {
            throw new InvalidUrlException("url must be 1 to " + MAX_LENGTH + " characters");
        }
        try {
            URI uri = new URI(url);
            if (!uri.isAbsolute()) {
                throw new InvalidUrlException("url must be absolute");
            }
            return uri.toString();
        } catch (URISyntaxException e) {
            throw new InvalidUrlException("url is malformed");
        }
    }
}
