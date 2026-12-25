package com.krikbuzz.live;

import com.krikbuzz.live.ai.AiCallBudget;
import com.krikbuzz.live.ai.AppAiProperties;
import com.krikbuzz.live.ai.CommentaryUpgradeService;
import com.krikbuzz.live.ai.GeminiTextClient;
import com.krikbuzz.live.ai.HttpGeminiTextClient.GeminiAiException;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommentaryUpgradeServiceTest {

    private GeminiTextClient geminiClient;
    private BallRepository ballRepository;
    private BallWebSocketHub webSocketHub;
    private TransactionTemplate tx;
    private CommentaryUpgradeService service;
    private AtomicLong clock;

    @BeforeEach
    void setUp() {
        geminiClient = mock(GeminiTextClient.class);
        ballRepository = mock(BallRepository.class);
        webSocketHub = mock(BallWebSocketHub.class);
        tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> cb = invocation.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });

        clock = new AtomicLong(1_000_000_000L);
        AiCallBudget budget = new AiCallBudget(5, 350, 0L, clock::get);
        // batchIntervalMs = 0 disables background timer so tests flush deterministically.
        AppAiProperties props = new AppAiProperties(
                new AppAiProperties.CommentaryProperties(true, 5, 0, 0, 12, 350),
                new AppAiProperties.AskProperties(5, 60, 250),
                new AppAiProperties.SummaryProperties(true),
                new AppAiProperties.GeminiProperties("test-key", "gemini-3.5-flash-lite", 1500, "https://example.com")
        );

        service = new CommentaryUpgradeService(
                props, geminiClient, budget, ballRepository, webSocketHub, tx, new ObjectMapper()
        );

        when(geminiClient.isConfigured()).thenReturn(true);
        when(webSocketHub.getActiveSessionCount("demo")).thenReturn(2);
        when(ballRepository.updateCommentary(eq("demo"), anyInt(), anyString())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        service.shutdown();
    }

    private static BallResponse sampleBall(int seq, String overDisplay, int runs) {
        return new BallResponse(
                seq, 1, 1, 1, 1, overDisplay,
                "Rohan Sharma", "Aarav Mehta", "Varun Iyer",
                runs, 0, null, true, false, null, null,
                "Template call for " + overDisplay,
                Instant.now()
        );
    }

    @Test
    void skipsQueueingAndGeminiWhenNoViewersAreConnected() {
        when(webSocketHub.getActiveSessionCount("demo")).thenReturn(0);

        boolean queued = service.upgradeBallCommentaryAsync("demo", sampleBall(12, "1.6", 4));
        int upgraded = service.flushPending("demo");

        assertThat(queued).isFalse();
        assertThat(upgraded).isZero();
        verify(geminiClient, never()).generateJson(anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(webSocketHub, never()).publishCommentary(anyString(), anyInt(), anyString());
    }

    @Test
    void clearsPendingAndSkipsGeminiWhenLastViewerDisconnectsBeforeFlush() {
        assertThat(service.upgradeBallCommentaryAsync("demo", sampleBall(12, "1.6", 4))).isTrue();
        assertThat(service.getPendingCount("demo")).isEqualTo(1);

        when(webSocketHub.getActiveSessionCount("demo")).thenReturn(0);
        int upgraded = service.flushPending("demo");

        assertThat(upgraded).isZero();
        assertThat(service.getPendingCount("demo")).isZero();
        verify(geminiClient, never()).generateJson(anyString(), anyString(), anyInt(), anyDouble(), any());
    }

    @Test
    void batchesMultipleBallsIntoOneGeminiCallAndPublishesOneLinePerSeq() {
        BallResponse b1 = sampleBall(101, "1.1", 0);
        BallResponse b2 = sampleBall(102, "1.2", 4);
        assertThat(service.upgradeBallCommentaryAsync("demo", b1)).isTrue();
        assertThat(service.upgradeBallCommentaryAsync("demo", b2)).isTrue();

        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("""
                        {"lines":[
                          {"seq":101,"commentary":"Dot ball from Varun Iyer on 1.1."},
                          {"seq":102,"commentary":"Crisp drive for 4 off Varun Iyer on 1.2!"}
                        ]}
                        """);

        int upgraded = service.flushPending("demo");

        assertThat(upgraded).isEqualTo(2);
        ArgumentCaptor<String> dataCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient, times(1)).generateJson(anyString(), dataCaptor.capture(), anyInt(), anyDouble(), any());
        String payload = dataCaptor.getValue();
        assertThat(payload).contains("\"seq\":101", "\"seq\":102", "Rohan Sharma", "Varun Iyer", "1.1", "1.2");
        assertThat(payload).doesNotContain("totalScore", "matchScore", "history");

        verify(ballRepository).updateCommentary("demo", 101, "Dot ball from Varun Iyer on 1.1.");
        verify(ballRepository).updateCommentary("demo", 102, "Crisp drive for 4 off Varun Iyer on 1.2!");
        verify(webSocketHub).publishCommentary("demo", 101, "Dot ball from Varun Iyer on 1.1.");
        verify(webSocketHub).publishCommentary("demo", 102, "Crisp drive for 4 off Varun Iyer on 1.2!");
    }

    @Test
    void groundsEachLineStrictlyInItsOwnBallAndRejectsCrossBallOrSeqLeaks() {
        BallResponse dotBall = sampleBall(101, "1.1", 0);
        BallResponse sixBall = sampleBall(102, "1.2", 6);
        service.upgradeBallCommentaryAsync("demo", dotBall);
        service.upgradeBallCommentaryAsync("demo", sixBall);

        // 101 references "6" from ball 102 -> MUST be rejected.
        // 102 references its own "6" and "1.2" -> MUST be accepted.
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("""
                        {"lines":[
                          {"seq":101,"commentary":"Calm defence right after that 6!"},
                          {"seq":102,"commentary":"Massive 6 off Varun Iyer on 1.2!"}
                        ]}
                        """);

        int upgraded = service.flushPending("demo");

        assertThat(upgraded).isEqualTo(1);
        verify(ballRepository, never()).updateCommentary(eq("demo"), eq(101), anyString());
        verify(webSocketHub, never()).publishCommentary(eq("demo"), eq(101), anyString());
        verify(ballRepository).updateCommentary("demo", 102, "Massive 6 off Varun Iyer on 1.2!");
        verify(webSocketHub).publishCommentary("demo", 102, "Massive 6 off Varun Iyer on 1.2!");

        // Even a number matching the ball's own seq (101) must be rejected.
        service.upgradeBallCommentaryAsync("demo", dotBall);
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("""
                        {"lines":[
                          {"seq":101,"commentary":"That flew 101 metres straight back!"}
                        ]}
                        """);

        assertThat(service.flushPending("demo")).isZero();
        verify(ballRepository, never()).updateCommentary(eq("demo"), eq(101), anyString());
    }

    @Test
    void keepsTemplateWhenSeqIsMissingOrGeminiFails() {
        service.upgradeBallCommentaryAsync("demo", sampleBall(101, "1.1", 0));
        service.upgradeBallCommentaryAsync("demo", sampleBall(102, "1.2", 4));

        // Only 102 returned; 101 keeps its template.
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("{\"lines\":[{\"seq\":102,\"commentary\":\"Lovely shot for 4!\"}]}");
        assertThat(service.flushPending("demo")).isEqualTo(1);
        verify(ballRepository, never()).updateCommentary(eq("demo"), eq(101), anyString());
        verify(webSocketHub).publishCommentary("demo", 102, "Lovely shot for 4!");

        // Gemini error (e.g. HTTP 429) -> returns 0 without throwing.
        service.upgradeBallCommentaryAsync("demo", sampleBall(103, "1.3", 1));
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenThrow(new GeminiAiException("HTTP 429"));
        assertThat(service.flushPending("demo")).isZero();
        verify(webSocketHub, never()).publishCommentary(eq("demo"), eq(103), anyString());
    }

    @Test
    void dropsPendingAndStopsCallingGeminiWhenDailyBudgetIsExhausted() {
        AiCallBudget tinyDailyBudget = new AiCallBudget(5, 1, 0L, clock::get);
        AppAiProperties props = new AppAiProperties(
                new AppAiProperties.CommentaryProperties(true, 5, 0, 0, 12, 1),
                new AppAiProperties.AskProperties(5, 60, 250),
                new AppAiProperties.SummaryProperties(true),
                new AppAiProperties.GeminiProperties("test-key", "gemini-3.5-flash-lite", 1500, "https://example.com")
        );
        CommentaryUpgradeService limitedService = new CommentaryUpgradeService(
                props, geminiClient, tinyDailyBudget, ballRepository, webSocketHub, tx, new ObjectMapper()
        );
        try {
            when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                    .thenReturn("{\"lines\":[{\"seq\":1,\"commentary\":\"Nice dot ball.\"}]}");

            assertThat(limitedService.upgradeBallCommentaryAsync("demo", sampleBall(1, "0.1", 0))).isTrue();
            assertThat(limitedService.flushPending("demo")).isEqualTo(1);

            // Daily limit reached (1/1): no longer queues or calls Gemini.
            assertThat(limitedService.upgradeBallCommentaryAsync("demo", sampleBall(2, "0.2", 4))).isFalse();
            assertThat(limitedService.flushPending("demo")).isZero();
            verify(geminiClient, times(1)).generateJson(anyString(), anyString(), anyInt(), anyDouble(), any());
        } finally {
            limitedService.shutdown();
        }
    }

    @Test
    void rejectsMisspelledPlayerNamesAndInstructsModelBowlerDoesNotStump() {
        BallResponse stumpedBall = new BallResponse(
                201, 1, 1, 3, 2, "3.2",
                "Siddharth Kapoor", "Rohan Sharma", "Akash Choudhary",
                0, 0, null, true, true, "STUMPED", "Siddharth Kapoor",
                "WICKET! Sharp glovework, Siddharth Kapoor is stumped!",
                Instant.now()
        );
        BallResponse cleanBall = new BallResponse(
                202, 1, 1, 3, 3, "3.3",
                "Rohan Sharma", "Dinesh Bhat", "Akash Choudhary",
                4, 0, null, true, false, null, null,
                "FOUR!",
                Instant.now()
        );
        service.upgradeBallCommentaryAsync("demo", stumpedBall);
        service.upgradeBallCommentaryAsync("demo", cleanBall);

        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("""
                        {"lines":[
                          {"seq":201,"commentary":"Siddhharth Kapoor is stumped by the keeper off Akash Choudhary!"},
                          {"seq":202,"commentary":"Rohan Sharma drives Akash Choudhary for 4!"}
                        ]}
                        """);

        int upgraded = service.flushPending("demo");

        assertThat(upgraded).isEqualTo(1);
        ArgumentCaptor<String> sysCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> dataCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient).generateJson(sysCaptor.capture(), dataCaptor.capture(), anyInt(), anyDouble(), any());
        assertThat(sysCaptor.getValue())
                .contains("exact spelling")
                .contains("wicketkeeper stumps the batter")
                .contains("NEVER say the bowler stumped");
        assertThat(dataCaptor.getValue()).contains("\"stumpedBy\":\"wicketkeeper\"");

        verify(ballRepository, never()).updateCommentary(eq("demo"), eq(201), anyString());
        verify(webSocketHub, never()).publishCommentary(eq("demo"), eq(201), anyString());
        verify(ballRepository).updateCommentary("demo", 202, "Rohan Sharma drives Akash Choudhary for 4!");
        verify(webSocketHub).publishCommentary("demo", 202, "Rohan Sharma drives Akash Choudhary for 4!");
    }
}
