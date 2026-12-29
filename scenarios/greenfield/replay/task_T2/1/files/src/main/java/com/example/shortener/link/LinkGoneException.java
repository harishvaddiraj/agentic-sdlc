package com.example.shortener.link;

/** The link existed but no longer redirects. */
public class LinkGoneException extends RuntimeException {
    public LinkGoneException(String code) {
        super("Link " + code + " is no longer available");
    }
}
