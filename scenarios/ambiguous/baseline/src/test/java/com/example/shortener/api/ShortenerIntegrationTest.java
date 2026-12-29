package com.example.shortener.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.shortener.link.Link;
import com.example.shortener.link.LinkRepository;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {"shortener.api-key=test-key", "shortener.creates-per-minute=1000",
        "spring.datasource.url=${SHORTENER_TEST_DB_URL:jdbc:h2:mem:api;DB_CLOSE_DELAY=-1}"})
@AutoConfigureMockMvc
class ShortenerIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired LinkRepository links;
    @Autowired JdbcClient jdbc;

    private static MockHttpServletRequestBuilder create(String json) {
        return post("/api/links").header("X-Api-Key", "test-key").contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private String createCode(String url) throws Exception {
        String location = mvc.perform(create("{\"url\":\"" + url + "\"}")).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        return location.substring(location.lastIndexOf('/') + 1);
    }

    @Test
    void createsRedirectsAndCounts() throws Exception {
        String code = createCode("https://example.com/page?q=1");
        mvc.perform(get("/" + code).header("Referer", "https://News.example.org/private?user=42"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://example.com/page?q=1"))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        mvc.perform(get("/api/links/" + code + "/stats").header("X-Api-Key", "test-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalClicks").value(1))
                .andExpect(jsonPath("$.last7Days[0].clicks").value(1))
                .andExpect(jsonPath("$.topReferrers[0].host").value("news.example.org"));
    }

    @Test
    void managementNeedsAKeyButRedirectsAndHealthDoNot() throws Exception {
        String code = createCode("https://example.com");
        mvc.perform(post("/api/links").contentType(MediaType.APPLICATION_JSON).content("{\"url\":\"https://example.com\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/links/" + code + "/stats").header("X-Api-Key", "wrong")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/" + code)).andExpect(status().isFound());
    }

    @Test
    void rejectsBadInputAndUnknownCodes() throws Exception {
        mvc.perform(create("{\"url\":\"javascript:alert(1)\"}")).andExpect(status().isBadRequest());
        mvc.perform(create("{}")).andExpect(status().isBadRequest());
        mvc.perform(create("{\"url\":\"https://example.com\",\"expiresAt\":\"2001-01-01T00:00:00Z\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/missing1")).andExpect(status().isNotFound());
    }

    @Test
    void expiredLinksAreGone() throws Exception {
        links.insert(new Link("expired1", "https://example.com", Instant.EPOCH, Instant.EPOCH.plusSeconds(1), 0, true));
        mvc.perform(get("/expired1")).andExpect(status().isGone());
    }

    @Test
    void redirectSurvivesAnalyticsFailure() throws Exception {
        String code = createCode("https://example.com/resilient");
        jdbc.sql("ALTER TABLE click_events RENAME TO click_events_offline").update();
        try {
            mvc.perform(get("/" + code)).andExpect(status().isFound());
        } finally {
            jdbc.sql("ALTER TABLE click_events_offline RENAME TO click_events").update();
        }
        assertThat(links.find(code).orElseThrow().clickCount()).isZero();
    }
}
