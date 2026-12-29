package com.example.shortener.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.shortener.link.Link;
import com.example.shortener.link.LinkRepository;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {"shortener.api-key=test-key", "shortener.safety.blocked-domains=bad.example",
        "spring.datasource.url=${SHORTENER_TEST_DB_URL:jdbc:h2:mem:blocked;DB_CLOSE_DELAY=-1}"})
@AutoConfigureMockMvc
class BlockedDestinationTest {
    @Autowired MockMvc mvc;
    @Autowired LinkRepository links;

    @Test
    void refusesNewAndExistingLinksToABlockedDomain() throws Exception {
        mvc.perform(post("/api/links").header("X-Api-Key", "test-key").contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\":\"https://shop.BAD.example/x\"}")).andExpect(status().isForbidden());
        links.insert(new Link("older", "https://bad.example/x", Instant.now(), null, 0, true));
        mvc.perform(get("/older")).andExpect(status().isForbidden());
    }
}
