package com.example.shortener.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.shortener.link.CodeGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {"shortener.api-key=test-key",
        "spring.datasource.url=${SHORTENER_TEST_DB_URL:jdbc:h2:mem:collision;DB_CLOSE_DELAY=-1}"})
@AutoConfigureMockMvc
class CodeCollisionTest {
    @Autowired MockMvc mvc;
    @MockitoBean CodeGenerator codes;

    private ResultActions create(String url) throws Exception {
        return mvc.perform(post("/api/links").header("X-Api-Key", "test-key").contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\":\"" + url + "\"}")).andExpect(status().isCreated());
    }

    @Test
    void aTakenCodeIsRedrawnAndTheFirstLinkIsUntouched() throws Exception {
        when(codes.next()).thenReturn("twin001", "twin001", "twin002");
        create("https://example.com/first").andExpect(jsonPath("$.code").value("twin001"));
        create("https://example.com/second").andExpect(jsonPath("$.code").value("twin002"));
        mvc.perform(get("/twin001")).andExpect(header().string("Location", "https://example.com/first"));
    }
}
