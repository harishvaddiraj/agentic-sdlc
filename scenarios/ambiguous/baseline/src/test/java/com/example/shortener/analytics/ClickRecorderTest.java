package com.example.shortener.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.shortener.link.Link;
import com.example.shortener.link.LinkRepository;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"shortener.api-key=test-key", "spring.datasource.url=${SHORTENER_TEST_DB_URL:jdbc:h2:mem:clicks;DB_CLOSE_DELAY=-1}"})
class ClickRecorderTest {
    @Autowired ClickRecorder recorder;
    @Autowired LinkRepository links;

    /** Regression test for totals that fell behind the access log on busy links. */
    @Test
    void countsEverySimultaneousClick() throws Exception {
        links.insert(new Link("busy", "https://example.com", Instant.now(), null, 0, true));
        int clicks = 200;
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < clicks; i++) {
                pool.submit(() -> {
                    start.await();
                    recorder.record("busy", null);
                    return null;
                });
            }
            start.countDown();
        }
        assertThat(links.find("busy").orElseThrow().clickCount()).isEqualTo(clicks);
    }

    @Test
    void keepsOnlyTheReferrerHost() {
        assertThat(ClickRecorder.host("https://Example.com/private?user=42")).isEqualTo("example.com");
        assertThat(ClickRecorder.host("not a url")).isNull();
        assertThat(ClickRecorder.host(null)).isNull();
    }
}
