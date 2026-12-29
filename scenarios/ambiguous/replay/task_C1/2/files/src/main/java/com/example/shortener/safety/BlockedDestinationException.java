package com.example.shortener.safety;

/** The message leaves out the matching rule, so callers cannot map the blocklist. */
public class BlockedDestinationException extends RuntimeException {
    public BlockedDestinationException() {
        super("This destination is not allowed");
    }
}
