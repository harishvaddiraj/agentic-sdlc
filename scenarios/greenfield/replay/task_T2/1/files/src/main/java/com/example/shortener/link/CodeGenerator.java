package com.example.shortener.link;

import com.example.shortener.config.ShortenerProperties;
import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/** Random rather than sequential codes, so links cannot be enumerated by counting. */
@Component
public class CodeGenerator {
    private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    private final SecureRandom random = new SecureRandom();
    private final int length;

    public CodeGenerator(ShortenerProperties properties) {
        this.length = properties.codeLength();
    }

    public String next() {
        StringBuilder code = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            code.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }
}
