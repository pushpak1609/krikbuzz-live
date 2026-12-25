package com.krikbuzz.live;

import com.krikbuzz.live.chat.ChatModerationService;
import com.krikbuzz.live.chat.ChatModerationService.ModerationOutcome;
import com.krikbuzz.live.chat.ChatModerationService.Source;
import com.krikbuzz.live.chat.GeminiModerationClient;
import com.krikbuzz.live.chat.GeminiModerationClient.ModerationVerdict;
import com.krikbuzz.live.chat.HttpGeminiModerationClient.GeminiModerationException;
import com.krikbuzz.live.chat.LocalChatBlocklist;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatModerationServiceTest {

    private final LocalChatBlocklist blocklist = new LocalChatBlocklist();

    @Test
    void usesGeminiVerdictWhenConfiguredAndSucceeds() {
        GeminiModerationClient gemini = mock(GeminiModerationClient.class);
        when(gemini.isConfigured()).thenReturn(true);
        when(gemini.check("What a six!")).thenReturn(new ModerationVerdict(true, "clean"));
        when(gemini.check("nuanced Hinglish abuse")).thenReturn(new ModerationVerdict(false, "abusive"));

        ChatModerationService service = new ChatModerationService(gemini, blocklist);

        ModerationOutcome allowed = service.moderate("What a six!");
        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.source()).isEqualTo(Source.GEMINI);

        ModerationOutcome blocked = service.moderate("nuanced Hinglish abuse");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.source()).isEqualTo(Source.GEMINI);
    }

    @Test
    void fallsBackToLocalBlocklistWhenGeminiTimesOutOrHitsQuota() {
        GeminiModerationClient gemini = mock(GeminiModerationClient.class);
        when(gemini.isConfigured()).thenReturn(true);
        when(gemini.check("Abe chutiya")).thenThrow(new GeminiModerationException("HTTP 429 quota exceeded"));
        when(gemini.check("Go Mumbai!")).thenThrow(new GeminiModerationException("timeout"));

        ChatModerationService service = new ChatModerationService(gemini, blocklist);

        ModerationOutcome blocked = service.moderate("Abe chutiya");
        assertThat(blocked.allowed()).isFalse();
        assertThat(blocked.source()).isEqualTo(Source.LOCAL_BLOCKLIST);

        ModerationOutcome allowed = service.moderate("Go Mumbai!");
        assertThat(allowed.allowed()).isTrue();
        assertThat(allowed.source()).isEqualTo(Source.LOCAL_BLOCKLIST);

        verify(gemini).check("Abe chutiya");
        verify(gemini).check("Go Mumbai!");
    }

    @Test
    void usesLocalBlocklistDirectlyWhenGeminiKeyIsUnset() {
        GeminiModerationClient gemini = mock(GeminiModerationClient.class);
        when(gemini.isConfigured()).thenReturn(false);

        ChatModerationService service = new ChatModerationService(gemini, blocklist);

        assertThat(service.moderate("ये चूतिया है").allowed()).isFalse();
        assertThat(service.moderate("Brilliant bowling!").allowed()).isTrue();
        verify(gemini, never()).check(anyString());
    }

    @Test
    void capsSlowGeminiCallAtTimeoutAndFallsBackToLocalBlocklist() {
        GeminiModerationClient slowGemini = mock(GeminiModerationClient.class);
        when(slowGemini.isConfigured()).thenReturn(true);
        when(slowGemini.check(anyString())).thenAnswer(invocation -> {
            Thread.sleep(1500);
            return new ModerationVerdict(true, "too late");
        });

        ChatModerationService service = new ChatModerationService(slowGemini, blocklist, 150);
        try {
            long startMs = System.currentTimeMillis();
            ModerationOutcome blocked = service.moderate("Abe chutiya");
            long elapsedMs = System.currentTimeMillis() - startMs;

            assertThat(elapsedMs).isLessThan(700);
            assertThat(blocked.allowed()).isFalse();
            assertThat(blocked.source()).isEqualTo(Source.LOCAL_BLOCKLIST);

            ModerationOutcome allowed = service.moderate("Go Mumbai!");
            assertThat(allowed.allowed()).isTrue();
            assertThat(allowed.source()).isEqualTo(Source.LOCAL_BLOCKLIST);
        } finally {
            service.shutdown();
        }
    }
}
