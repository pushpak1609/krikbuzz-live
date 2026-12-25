package com.krikbuzz.live.ai;

import java.util.Map;

/**
 * Minimal abstraction over Gemini structured-JSON text generation so all AI features
 * can be tested deterministically with a mocked client.
 */
public interface GeminiTextClient {

    boolean isConfigured();

    /**
     * Generates a JSON string following {@code responseSchema}.
     * Callers must place security rules in {@code systemInstruction} and pass untrusted
     * content as JSON data inside {@code userDataJson}.
     */
    String generateJson(
            String systemInstruction,
            String userDataJson,
            int maxOutputTokens,
            double temperature,
            Map<String, Object> responseSchema
    );
}
