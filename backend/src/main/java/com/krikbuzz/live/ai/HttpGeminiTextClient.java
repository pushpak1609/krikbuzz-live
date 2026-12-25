package com.krikbuzz.live.ai;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Calls the Gemini Developer API (v1beta generateContent) with structured JSON output,
 * strict timeout, and API key passed via header so credentials never leak into URLs or logs.
 */
@Component
public class HttpGeminiTextClient implements GeminiTextClient {

    private final AppAiProperties.GeminiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public HttpGeminiTextClient(AppAiProperties aiProperties, ObjectMapper objectMapper) {
        this.properties = aiProperties.gemini();
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.timeoutMs()))
                .build();
    }

    @Override
    public boolean isConfigured() {
        return properties.isConfigured();
    }

    @Override
    public String generateJson(
            String systemInstruction,
            String userDataJson,
            int maxOutputTokens,
            double temperature,
            Map<String, Object> responseSchema
    ) {
        if (!isConfigured()) {
            throw new IllegalStateException("Gemini API key is not configured");
        }

        String requestBody = buildRequestBody(
                systemInstruction,
                userDataJson,
                maxOutputTokens,
                temperature,
                responseSchema
        );
        URI endpoint = buildEndpointUri();

        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", properties.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody))
                .build();

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new GeminiAiException("Gemini request interrupted", ex);
        } catch (Exception ex) {
            throw new GeminiAiException("Gemini request failed: " + ex.getClass().getSimpleName(), ex);
        }

        int status = response.statusCode();
        if (status == 429) {
            throw new GeminiAiException("Gemini API quota exceeded (HTTP 429)");
        }
        if (status < 200 || status >= 300) {
            throw new GeminiAiException("Gemini API returned HTTP " + status);
        }

        return extractCandidateText(response.body());
    }

    private URI buildEndpointUri() {
        String base = properties.baseUrl().endsWith("/")
                ? properties.baseUrl().substring(0, properties.baseUrl().length() - 1)
                : properties.baseUrl();
        return URI.create(base + "/v1beta/models/" + properties.model() + ":generateContent");
    }

    String buildRequestBody(
            String systemInstruction,
            String userDataJson,
            int maxOutputTokens,
            double temperature,
            Map<String, Object> responseSchema
    ) {
        Map<String, Object> generationConfig = new LinkedHashMap<>();
        generationConfig.put("temperature", temperature);
        generationConfig.put("maxOutputTokens", maxOutputTokens);
        generationConfig.put("responseMimeType", "application/json");
        if (responseSchema != null && !responseSchema.isEmpty()) {
            generationConfig.put("responseSchema", responseSchema);
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("system_instruction", Map.of(
                "parts", List.of(Map.of("text", systemInstruction))
        ));
        payload.put("contents", List.of(Map.of(
                "role", "user",
                "parts", List.of(Map.of("text", userDataJson))
        )));
        payload.put("generationConfig", generationConfig);
        return objectMapper.writeValueAsString(payload);
    }

    String extractCandidateText(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new GeminiAiException("Gemini API returned empty body");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody);
        } catch (Exception ex) {
            throw new GeminiAiException("Gemini API returned invalid JSON", ex);
        }

        JsonNode blockReason = root.path("promptFeedback").path("blockReason");
        if (!blockReason.isMissingNode() && !blockReason.isNull() && !blockReason.asString("").isBlank()) {
            throw new GeminiAiException("Gemini prompt blocked by safety filter");
        }

        JsonNode candidates = root.path("candidates");
        if (!candidates.isArray() || candidates.isEmpty()) {
            throw new GeminiAiException("Gemini API returned no candidates");
        }

        JsonNode firstCandidate = candidates.get(0);
        String finishReason = firstCandidate.path("finishReason").asString("");
        if ("SAFETY".equalsIgnoreCase(finishReason) || "PROHIBITED_CONTENT".equalsIgnoreCase(finishReason)) {
            throw new GeminiAiException("Gemini response blocked by safety filter");
        }

        String text = firstCandidate.path("content").path("parts").path(0).path("text").asString("");
        if (text.isBlank()) {
            throw new GeminiAiException("Gemini API returned empty candidate text");
        }
        return text;
    }

    public static class GeminiAiException extends RuntimeException {
        public GeminiAiException(String message) {
            super(message);
        }

        public GeminiAiException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
