package com.krikbuzz.live;

import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.BallSimulatorService;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchDtos.BallsResponse;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.match.MatchService;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class BallWebSocketIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private BallSimulatorService simulatorService;

    @Autowired
    private BallWebSocketHub webSocketHub;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoSpyBean
    private MatchService matchService;

    private final List<WebSocket> openSockets = new ArrayList<>();

    @BeforeEach
    void setUp() {
        reset(matchService);
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        matchRepository.save(new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 20));
    }

    @AfterEach
    void tearDown() {
        for (WebSocket ws : openSockets) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "test done").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                ws.abort();
            }
        }
        openSockets.clear();
        reset(matchService);
    }

    @Test
    void streamsCommittedBallsInStrictOrderWithBallTypeAndIntegerSeq() throws Exception {
        RecordingClient client = connect("demo", 0);

        for (int i = 0; i < 8; i++) {
            simulatorService.simulateNextBall("demo");
        }

        List<JsonNode> messages = client.awaitMessages(8, 5, TimeUnit.SECONDS);
        assertThat(messages).hasSize(8);

        List<Integer> seqs = new ArrayList<>();
        for (JsonNode msg : messages) {
            assertThat(msg.get("type").asString()).isEqualTo("ball");
            assertThat(msg.get("seq").isIntegralNumber()).isTrue();
            assertThat(msg.get("matchId").asString()).isEqualTo("demo");
            assertThat(msg.has("batter")).isTrue();
            assertThat(msg.has("commentary")).isTrue();
            seqs.add(msg.get("seq").asInt());
        }
        assertThat(seqs).containsExactly(1, 2, 3, 4, 5, 6, 7, 8);
    }

    @Test
    void reconnectReplaysMissedBallsInOrderBeforeLiveOnesWithoutDuplicates() throws Exception {
        for (int i = 0; i < 5; i++) {
            simulatorService.simulateNextBall("demo");
        }

        RecordingClient client = connect("demo", 2);

        List<JsonNode> replayed = client.awaitMessages(3, 5, TimeUnit.SECONDS);
        assertThat(extractSeqs(replayed)).containsExactly(3, 4, 5);

        simulatorService.simulateNextBall("demo");
        simulatorService.simulateNextBall("demo");

        List<JsonNode> all = client.awaitMessages(5, 5, TimeUnit.SECONDS);
        assertThat(extractSeqs(all)).containsExactly(3, 4, 5, 6, 7);
    }

    @Test
    void liveEdgeConnectSkipsReplayQueryAndReceivesNextBall() throws Exception {
        matchRepository.save(new Match("live-edge", 1, "Mumbai Strikers", "Bangalore Royals", 20));
        for (int i = 0; i < 3; i++) {
            simulatorService.simulateNextBall("live-edge");
        }
        reset(matchService);

        RecordingClient client = connect("live-edge", 3);
        simulatorService.simulateNextBall("live-edge");

        List<JsonNode> messages = client.awaitMessages(1, 5, TimeUnit.SECONDS);
        assertThat(extractSeqs(messages)).containsExactly(4);
        org.mockito.Mockito.verify(matchService, org.mockito.Mockito.never()).getBallsSince(eq("live-edge"), eq(3));
    }

    @Test
    void raceDuringReplayHasNoGapsNoDuplicatesAndKeepsReplayBeforeLive() throws Exception {
        // Seed initial deliveries 1..5
        for (int i = 0; i < 5; i++) {
            simulatorService.simulateNextBall("demo");
        }

        CountDownLatch insideReplay = new CountDownLatch(1);
        CountDownLatch allowReplayToReturn = new CountDownLatch(1);
        AtomicBoolean intercepted = new AtomicBoolean(false);

        doAnswer(invocation -> {
            BallsResponse snapshot = (BallsResponse) invocation.callRealMethod();
            if (intercepted.compareAndSet(false, true)) {
                insideReplay.countDown();
                if (!allowReplayToReturn.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to resume replay");
                }
            }
            return snapshot;
        }).when(matchService).getBallsSince(eq("demo"), eq(2));

        // Client connects with since=2; server reads [3,4,5] and pauses BEFORE finishing replay.
        RecordingClient client = connect("demo", 2);
        assertThat(insideReplay.await(5, TimeUnit.SECONDS)).isTrue();

        // Bowl balls 6, 7, 8 RIGHT IN THE MIDDLE of the replay window!
        BallResponse b6 = simulatorService.simulateNextBall("demo");
        BallResponse b7 = simulatorService.simulateNextBall("demo");
        BallResponse b8 = simulatorService.simulateNextBall("demo");
        assertThat(List.of(b6.seq(), b7.seq(), b8.seq())).containsExactly(6, 7, 8);

        // Now allow replay to complete and transition to LIVE.
        allowReplayToReturn.countDown();

        // Also bowl 9 right after replay resumes.
        List<JsonNode> afterRace = client.awaitMessages(6, 5, TimeUnit.SECONDS);
        assertThat(extractSeqs(afterRace)).containsExactly(3, 4, 5, 6, 7, 8);

        simulatorService.simulateNextBall("demo");
        List<JsonNode> finalMessages = client.awaitMessages(7, 5, TimeUnit.SECONDS);
        assertThat(extractSeqs(finalMessages)).containsExactly(3, 4, 5, 6, 7, 8, 9);
    }

    @Test
    void rolledBackBallIsNeverBroadcast() throws Exception {
        RecordingClient client = connect("demo", 0);

        // Force a transaction rollback after saving a ball.
        assertThatThrownBy(() -> transactionTemplate.execute(status -> {
            ballRepository.saveAndFlush(new Ball(
                    "demo", 1, 1, 1, 0, 1,
                    4, 0, null, true, false, null,
                    "A", "B", "C", null, "Should roll back"
            ));
            throw new IllegalStateException("forced rollback");
        })).isInstanceOf(IllegalStateException.class);

        // Give any accidental broadcast a moment, then bowl a real committed ball.
        Thread.sleep(150);
        assertThat(client.received()).isEmpty();

        BallResponse committed = simulatorService.simulateNextBall("demo");
        assertThat(committed.seq()).isEqualTo(1);

        List<JsonNode> messages = client.awaitMessages(1, 5, TimeUnit.SECONDS);
        assertThat(extractSeqs(messages)).containsExactly(1);
        assertThat(messages.getFirst().get("commentary").asString()).isNotEqualTo("Should roll back");
    }

    @Test
    void handshakeRejectsInvalidMatchIdOrNegativeSince() {
        assertHandshakeStatus("ws://localhost:" + port + "/ws?matchId=missing&since=0", 404);
        assertHandshakeStatus("ws://localhost:" + port + "/ws?matchId=demo&since=-1", 400);
        assertHandshakeStatus("ws://localhost:" + port + "/ws?since=0", 400);
        assertHandshakeStatus("ws://localhost:" + port + "/ws?matchId=demo&since=abc", 400);
    }

    @Test
    void closedSessionIsCleanedUpFromHub() throws Exception {
        int baseline = webSocketHub.getActiveSessionCount("demo");
        RecordingClient client = connect("demo", 0);

        awaitCondition(() -> webSocketHub.getActiveSessionCount("demo") == baseline + 1, 3000);

        client.socket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(2, TimeUnit.SECONDS);
        openSockets.remove(client.socket);

        awaitCondition(() -> webSocketHub.getActiveSessionCount("demo") == baseline, 3000);
    }

    private void assertHandshakeStatus(String url, int expectedStatus) {
        HttpClient httpClient = HttpClient.newHttpClient();
        CompletableFuture<WebSocket> future = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create(url), new WebSocket.Listener() {});

        assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(WebSocketHandshakeException.class)
                .satisfies(ex -> {
                    WebSocketHandshakeException wsEx = (WebSocketHandshakeException) ex.getCause();
                    assertThat(wsEx.getResponse().statusCode()).isEqualTo(expectedStatus);
                });
    }

    private RecordingClient connect(String matchId, int since) throws Exception {
        HttpClient httpClient = HttpClient.newHttpClient();
        RecordingClient listener = new RecordingClient(objectMapper);
        URI uri = URI.create("ws://localhost:" + port + "/ws?matchId=" + matchId + "&since=" + since);
        WebSocket ws = httpClient.newWebSocketBuilder().buildAsync(uri, listener).get(5, TimeUnit.SECONDS);
        listener.socket = ws;
        openSockets.add(ws);
        return listener;
    }

    private static List<Integer> extractSeqs(List<JsonNode> nodes) {
        return nodes.stream().map(n -> n.get("seq").asInt()).toList();
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static final class RecordingClient implements WebSocket.Listener {
        private final ObjectMapper objectMapper;
        private final CopyOnWriteArrayList<JsonNode> messages = new CopyOnWriteArrayList<>();
        private final StringBuilder buffer = new StringBuilder();
        WebSocket socket;

        RecordingClient(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String json = buffer.toString();
                buffer.setLength(0);
                messages.add(objectMapper.readTree(json));
            }
            webSocket.request(1);
            return CompletableFuture.completedFuture(null);
        }

        List<JsonNode> received() {
            return List.copyOf(messages);
        }

        List<JsonNode> awaitMessages(int expectedCount, long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (System.nanoTime() < deadline) {
                if (messages.size() >= expectedCount) {
                    return List.copyOf(messages);
                }
                Thread.sleep(15);
            }
            return List.copyOf(messages);
        }
    }
}
