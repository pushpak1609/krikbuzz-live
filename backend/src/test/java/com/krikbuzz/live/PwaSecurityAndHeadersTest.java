package com.krikbuzz.live;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PwaSecurityAndHeadersTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void pwaStaticPathsArePubliclyPermittedBySecurity() throws Exception {
        // Static frontend files are copied into classpath:/static only inside Docker,
        // so in unit tests we assert Spring Security permits them (404 rather than 401/403).
        for (String path : new String[]{
                "/sw.js",
                "/manifest.webmanifest",
                "/icons/icon-192.png",
                "/icons/icon-512.png",
                "/icons/icon-maskable-512.png",
                "/icons/apple-touch-icon.png",
                "/favicon.svg"
        }) {
            mockMvc.perform(get(path))
                    .andExpect(status().is(allOf(not(401), not(403))));
        }
    }

    @Test
    void serviceWorkerAndShellHeadersPreventStaleDeployCaching() throws Exception {
        mockMvc.perform(get("/sw.js"))
                .andExpect(status().is(allOf(not(401), not(403))))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate"))
                .andExpect(header().string("Service-Worker-Allowed", "/"));

        mockMvc.perform(get("/manifest.webmanifest"))
                .andExpect(status().is(allOf(not(401), not(403))))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));

        mockMvc.perform(get("/index.html"))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate"));

        mockMvc.perform(get("/"))
                .andExpect(status().isNotFound())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate"));
    }

    @Test
    void missingStaticAssetsReturn404Not500() throws Exception {
        for (String path : new String[]{
                "/assets/missing-bundle.js",
                "/assets/missing-style.css",
                "/icons/missing-icon.png",
                "/missing.svg"
        }) {
            mockMvc.perform(get(path))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    void protectedEndpointsRemainProtected() throws Exception {
        mockMvc.perform(get("/api/matches/demo/predictions"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/matches/demo/chat"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/matches/demo/ask"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/matches/demo/simulate"))
                .andExpect(status().isUnauthorized());
    }
}
