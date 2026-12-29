package com.example.shortener.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {"shortener.api-key=test-key", "shortener.creates-per-minute=1000",
        "spring.datasource.url=${SHORTENER_TEST_DB_URL:jdbc:h2:mem:lifecycle;DB_CLOSE_DELAY=-1}"})
@AutoConfigureMockMvc
class LinkLifecycleTest {
    @Autowired MockMvc mvc;

    private ResultActions create(String alias) throws Exception {
        return mvc.perform(post("/api/links").header("X-Api-Key", "test-key").contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\":\"https://example.com\",\"alias\":\"" + alias + "\"}"));
    }

    @Test
    void aliasBecomesTheCodeAndCannotBeTakenTwice() throws Exception {
        create("spring-sale").andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("spring-sale"));
        mvc.perform(get("/spring-sale")).andExpect(status().isFound());
        create("spring-sale").andExpect(status().isConflict());
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "has space", "a/b/c", "Actuator", "metrics"})
    void rejectsUnusableAliases(String alias) throws Exception {
        create(alias).andExpect(status().isBadRequest());
    }

    @Test
    void deactivatedLinkStopsRedirectingButKeepsItsHistory() throws Exception {
        create("retired").andExpect(status().isCreated());
        mvc.perform(get("/retired")).andExpect(status().isFound());
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/links/retired").header("X-Api-Key", "test-key")).andExpect(status().isNoContent());
        }
        mvc.perform(get("/retired")).andExpect(status().isGone());
        mvc.perform(get("/api/links/retired/stats").header("X-Api-Key", "test-key"))
                .andExpect(jsonPath("$.totalClicks").value(1));
        create("retired").andExpect(status().isConflict());
    }

    @Test
    void deactivationNeedsAKeyAndAnExistingLink() throws Exception {
        mvc.perform(delete("/api/links/whatever")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/links/whatever").header("X-Api-Key", "test-key")).andExpect(status().isNotFound());
    }
}
