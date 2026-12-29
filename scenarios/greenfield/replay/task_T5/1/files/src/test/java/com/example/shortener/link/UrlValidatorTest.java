package com.example.shortener.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"shortener.api-key=test-key", "shortener.base-url=https://sho.rt"})
class UrlValidatorTest {
    @Autowired UrlValidator validator;

    @ParameterizedTest
    @ValueSource(strings = {"https://example.com", "http://example.com:8080/a?b=c#d", "HTTPS://EXAMPLE.COM/x"})
    void acceptsWebUrls(String url) {
        assertThat(validator.requireValid(url)).isEqualTo(url);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "example.com", "/relative", "https://", "javascript:alert(1)", "data:text/html,x",
            "file:///etc/passwd", "ftp://example.com", "https://user:pw@example.com", "https://exa mple.com",
            "https://sho.rt/abc1234"})
    void rejectsEverythingElse(String url) {
        assertThatThrownBy(() -> validator.requireValid(url)).isInstanceOf(InvalidUrlException.class);
    }

    @Test
    void rejectsOverlongUrls() {
        assertThatThrownBy(() -> validator.requireValid("https://example.com/" + "a".repeat(2048)))
                .isInstanceOf(InvalidUrlException.class);
    }
}
