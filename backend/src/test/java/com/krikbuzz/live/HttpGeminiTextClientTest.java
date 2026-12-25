package com.krikbuzz.live;

import com.krikbuzz.live.ai.AppAiProperties;
import com.krikbuzz.live.ai.HttpGeminiTextClient;
import com.krikbuzz.live.ai.HttpGeminiTextClient.GeminiAiException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HttpGeminiTextClientTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private HttpGeminiTextClient startMockServer(
            int statusCode,
            String responseBody,
            AtomicReference<String> capturedApiKey,
            AtomicReference<String> capturedQuery,
            AtomicReference<String> capturedBody
    ) throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            capturedApiKey.set(exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            capturedQuery.set(exchange.getRequestURI().getRawQuery());
            capturedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        String baseUrl = "http://localhost:" + server.getAddress().getPort();
        AppAiProperties props = new AppAiProperties(
                null,
                null,
                null,
                new AppAiProperties.GeminiProperties("secret-test-key", "gemini-3.5-flash-lite", 2000, baseUrl)
        );
        return new HttpGeminiTextClient(props, new ObjectMapper());
    }

    @Test
    void sendsApiKeyInHeaderAndSeparatesSystemInstructionFromUserData() throws Exception {
        AtomicReference<String> apiKey = new AtomicReference<>();
        AtomicReference<String> query = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        String response = """
                {
                  "candidates": [{
                    "content": { "parts": [{ "text": "{\\"answer\\":\\"ok\\"}" }] },
                    "finishReason": "STOP"
                  }]
                }
                """;
        HttpGeminiTextClient client = startMockServer(200, response, apiKey, query, body);

        String result = client.generateJson("SYSTEM RULES", "{\"question\":\"hi\"}", 64, 0.0, Map.of("type", "OBJECT"));

        assertThat(result).isEqualTo("{\"answer\":\"ok\"}");
        assertThat(apiKey.get()).isEqualTo("secret-test-key");
        assertThat(query.get()).isNull();
        assertThat(body.get()).contains("system_instruction", "SYSTEM RULES", "question");
    }

    @Test
    void throwsOnQuota429AndSafetyBlock() throws Exception {
        AtomicReference<String> unused = new AtomicReference<>();
        HttpGeminiTextClient client429 = startMockServer(429, "{}", unused, unused, unused);
        assertThatThrownBy(() -> client429.generateJson("sys", "{}", 64, 0.0, Map.of()))
                .isInstanceOf(GeminiAiException.class)
                .hasMessageContaining("429");
        server.stop(0);

        String blocked = """
                { "promptFeedback": { "blockReason": "SAFETY" } }
                """;
        HttpGeminiTextClient clientBlocked = startMockServer(200, blocked, unused, unused, unused);
        assertThatThrownBy(() -> clientBlocked.generateJson("sys", "{}", 64, 0.0, Map.of()))
                .isInstanceOf(GeminiAiException.class)
                .hasMessageContaining("safety");
    }
}
