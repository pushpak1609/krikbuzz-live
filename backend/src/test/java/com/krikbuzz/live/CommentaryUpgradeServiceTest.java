package com.krikbuzz.live;

import com.krikbuzz.live.ai.AiCallBudget;
import com.krikbuzz.live.ai.AppAiProperties;
import com.krikbuzz.live.ai.CommentaryUpgradeService;
import com.krikbuzz.live.ai.GeminiTextClient;
import com.krikbuzz.live.ai.HttpGeminiTextClient.GeminiAiException;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.ws.BallWebSocketHub;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommentaryUpgradeServiceTest {

    private GeminiTextClient geminiClient;
    private BallRepository ballRepository;
    private BallWebSocketHub webSocketHub;
    private CommentaryUpgradeService service;
    private AtomicLong clock;

    @BeforeEach
    void setUp() {
        geminiClient = mock(GeminiTextClient.class);
        ballRepository = mock(BallRepository.class);
        webSocketHub = mock(BallWebSocketHub.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> cb = invocation.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });

        clock = new AtomicLong(1_000_000_000L);
        AiCallBudget budget = new AiCallBudget(10, 0L, clock::get);
        AppAiProperties props = new AppAiProperties(
                new AppAiProperties.CommentaryProperties(true, 10, 0),
                new AppAiProperties.AskProperties(5, 60, 250),
                new AppAiProperties.SummaryProperties(true),
                new AppAiProperties.GeminiProperties("test-key", "gemini-3.5-flash-lite", 1500, "https://example.com")
        );

        service = new CommentaryUpgradeService(
                props, geminiClient, budget, ballRepository, webSocketHub, tx, new ObjectMapper()
        );

        when(geminiClient.isConfigured()).thenReturn(true);
        when(webSocketHub.getActiveSessionCount("demo")).thenReturn(2);
        when(ballRepository.updateCommentary(eq("demo"), eq(12), anyString())).thenReturn(1);
    }

    private static BallResponse sampleBall() {
        return new BallResponse(
                12, 1, 1, 1, 6, "1.6",
                "Rohan Sharma", "Aarav Mehta", "Varun Iyer",
                4, 0, null, true, false, null, null,
                "FOUR! Rohan Sharma cracks it to the boundary.",
                Instant.now()
        );
    }

    @Test
    void skipsGeminiWhenNoViewersAreConnected() {
        when(webSocketHub.getActiveSessionCount("demo")).thenReturn(0);

        boolean upgraded = service.upgradeBallCommentary("demo", sampleBall());

        assertThat(upgraded).isFalse();
        verify(geminiClient, never()).generateJson(anyString(), anyString(), anyInt(), anyDouble(), any());
        verify(webSocketHub, never()).publishCommentary(anyString(), anyInt(), anyString());
    }

    @Test
    void sendsOnlySingleBallDataAndPublishesGroundedUpgrade() {
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("{\"commentary\":\"Crisp drive for 4 off Varun Iyer on 1.6!\"}");

        boolean upgraded = service.upgradeBallCommentary("demo", sampleBall());

        assertThat(upgraded).isTrue();
        ArgumentCaptor<String> dataCaptor = ArgumentCaptor.forClass(String.class);
        verify(geminiClient).generateJson(anyString(), dataCaptor.capture(), anyInt(), anyDouble(), any());
        String payload = dataCaptor.getValue();
        assertThat(payload).contains("Rohan Sharma", "Varun Iyer", "1.6");
        assertThat(payload).doesNotContain("totalScore", "matchScore", "history");

        verify(ballRepository).updateCommentary("demo", 12, "Crisp drive for 4 off Varun Iyer on 1.6!");
        verify(webSocketHub).publishCommentary("demo", 12, "Crisp drive for 4 off Varun Iyer on 1.6!");
    }

    @Test
    void rejectsInventedNumbersAndKeepsTemplate() {
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenReturn("{\"commentary\":\"Blazing 148 km/h delivery hammered for 4!\"}");

        boolean upgraded = service.upgradeBallCommentary("demo", sampleBall());

        assertThat(upgraded).isFalse();
        verify(ballRepository, never()).updateCommentary(anyString(), anyInt(), anyString());
        verify(webSocketHub, never()).publishCommentary(anyString(), anyInt(), anyString());
    }

    @Test
    void handlesGeminiFailureWithoutThrowingOrPublishing() {
        when(geminiClient.generateJson(anyString(), anyString(), anyInt(), anyDouble(), any()))
                .thenThrow(new GeminiAiException("HTTP 429"));

        boolean upgraded = service.upgradeBallCommentary("demo", sampleBall());

        assertThat(upgraded).isFalse();
        verify(webSocketHub, never()).publishCommentary(anyString(), anyInt(), anyString());
    }
}
