package com.krikbuzz.live;

import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchDtos.BallsResponse;
import com.krikbuzz.live.match.MatchService;
import com.krikbuzz.live.ws.AppWebSocketProperties;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BallWebSocketHubTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private BallWebSocketHub hub;

    @AfterEach
    void tearDown() {
        if (hub != null) {
            hub.shutdown();
        }
    }

    @Test
    void slowAndFailingClientsNeverDelayHealthyClientAndAreCleanedUp() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.getBallsSince(anyString(), anyInt())).thenReturn(new BallsResponse(List.of()));

        // Short send timeout so the stalled session is evicted promptly.
        AppWebSocketProperties props = new AppWebSocketProperties(
                List.of("*"),
                80,
                512 * 1024,
                2048,
                2 * 1024 * 1024,
                512
        );
        hub = new BallWebSocketHub(matchService, objectMapper, props);

        CopyOnWriteArrayList<Integer> healthySeqs = new CopyOnWriteArrayList<>();
        CountDownLatch healthyReceivedAll = new CountDownLatch(5);
        WebSocketSession healthy = mockSession("healthy", message -> {
            JsonNode node = objectMapper.readTree(((TextMessage) message).getPayload());
            healthySeqs.add(node.get("seq").asInt());
            healthyReceivedAll.countDown();
        });

        AtomicBoolean slowClosed = new AtomicBoolean(false);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        WebSocketSession slow = mockSession("slow", message -> {
            try {
                releaseSlow.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        when(slow.isOpen()).thenAnswer(inv -> !slowClosed.get());
        org.mockito.Mockito.doAnswer(inv -> {
            slowClosed.set(true);
            releaseSlow.countDown();
            return null;
        }).when(slow).close(org.mockito.ArgumentMatchers.any(CloseStatus.class));

        AtomicBoolean failingClosed = new AtomicBoolean(false);
        WebSocketSession failing = mockSession("failing", message -> {
            throw new IOException("Broken pipe");
        });
        when(failing.isOpen()).thenAnswer(inv -> !failingClosed.get());
        org.mockito.Mockito.doAnswer(inv -> {
            failingClosed.set(true);
            return null;
        }).when(failing).close(org.mockito.ArgumentMatchers.any(CloseStatus.class));

        hub.registerAndReplay(healthy, "demo", 0);
        hub.registerAndReplay(slow, "demo", 0);
        hub.registerAndReplay(failing, "demo", 0);

        // Wait briefly for replay phase to complete.
        Thread.sleep(60);

        long startNanos = System.nanoTime();
        hub.publishBall("demo", sampleBall(1));
        Thread.sleep(150); // Exceeds 80ms send time limit for the slow client
        hub.publishBall("demo", sampleBall(2));
        hub.publishBall("demo", sampleBall(3));
        hub.publishBall("demo", sampleBall(4));
        hub.publishBall("demo", sampleBall(5));
        long publishElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

        // Publisher itself must return fast (only our 150ms sleep + tiny overhead).
        assertThat(publishElapsedMs).isLessThan(1000);
        assertThat(healthyReceivedAll.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(healthySeqs).containsExactly(1, 2, 3, 4, 5);

        // Both failing and stalled sessions must be evicted and closed.
        awaitCondition(() -> hub.getActiveSessionCount("demo") == 1, 2000);
        assertThat(failingClosed.get()).isTrue();
        assertThat(slowClosed.get()).isTrue();
    }

    @Test
    void overflowingQueueEvictsSlowConsumerWithoutAffectingHealthyOne() throws Exception {
        MatchService matchService = mock(MatchService.class);
        when(matchService.getBallsSince(anyString(), anyInt())).thenReturn(new BallsResponse(List.of()));

        AppWebSocketProperties props = new AppWebSocketProperties(
                List.of("*"),
                5000,
                512 * 1024,
                2, // Tiny queue limit so slow client overflows fast
                2 * 1024 * 1024,
                512
        );
        hub = new BallWebSocketHub(matchService, objectMapper, props);

        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        AtomicBoolean slowClosed = new AtomicBoolean(false);
        WebSocketSession slow = mockSession("slow-overflow", message -> {
            slowStarted.countDown();
            try {
                releaseSlow.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        when(slow.isOpen()).thenAnswer(inv -> !slowClosed.get());
        org.mockito.Mockito.doAnswer(inv -> {
            slowClosed.set(true);
            releaseSlow.countDown();
            return null;
        }).when(slow).close(org.mockito.ArgumentMatchers.any(CloseStatus.class));

        CopyOnWriteArrayList<Integer> healthySeqs = new CopyOnWriteArrayList<>();
        WebSocketSession healthy = mockSession("healthy-overflow", message -> {
            JsonNode node = objectMapper.readTree(((TextMessage) message).getPayload());
            healthySeqs.add(node.get("seq").asInt());
        });

        hub.registerAndReplay(slow, "demo", 0);
        hub.registerAndReplay(healthy, "demo", 0);
        Thread.sleep(60);

        hub.publishBall("demo", sampleBall(1));
        assertThat(slowStarted.await(2, TimeUnit.SECONDS)).isTrue();

        // Fill slow client's tiny queue of 2 messages, then push one more to overflow.
        hub.publishBall("demo", sampleBall(2));
        hub.publishBall("demo", sampleBall(3));
        hub.publishBall("demo", sampleBall(4));

        awaitCondition(() -> hub.getActiveSessionCount("demo") == 1, 2000);
        awaitCondition(() -> healthySeqs.size() == 4, 2000);
        awaitCondition(slowClosed::get, 2000);

        assertThat(slowClosed.get()).isTrue();
        assertThat(healthySeqs).containsExactly(1, 2, 3, 4);
    }

    @FunctionalInterface
    private interface MessageConsumer {
        void accept(WebSocketMessage<?> message) throws Exception;
    }

    private static WebSocketSession mockSession(String id, MessageConsumer onSend) throws IOException {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        org.mockito.Mockito.doAnswer(inv -> {
            WebSocketMessage<?> msg = inv.getArgument(0);
            onSend.accept(msg);
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(WebSocketMessage.class));
        return session;
    }

    private static BallResponse sampleBall(int seq) {
        return new BallResponse(
                seq, 1, 1, 0, seq, "0." + seq,
                "Batter", "NonStriker", "Bowler",
                1, 0, null, true, false, null, null,
                "Delivery " + seq, Instant.now()
        );
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
