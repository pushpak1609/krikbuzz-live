package com.krikbuzz.live;

import com.krikbuzz.live.ai.AiDtos.InningsSummaryDto;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.chat.ChatWebSocketHub;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchDtos.BallsResponse;
import com.krikbuzz.live.match.MatchService;
import com.krikbuzz.live.redis.AppRedisProperties;
import com.krikbuzz.live.redis.NoOpWsEventRelay;
import com.krikbuzz.live.redis.RedisRelayConfig;
import com.krikbuzz.live.redis.RedisWsEventRelay;
import com.krikbuzz.live.redis.WsEventRelay;
import com.krikbuzz.live.ws.AppWebSocketProperties;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedisRelayHubTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AppWebSocketProperties wsProps = new AppWebSocketProperties(
            List.of("*"), 2000, 512 * 1024, 2048, 2 * 1024 * 1024, 512
    );

    @Test
    void relayConfigSelectsNoOpWithoutRedisUrlAndRedisWhenSet() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(RedisRelayConfig.class)
                .withBean(ObjectMapper.class, () -> objectMapper)
                .withBean(AppRedisProperties.class, () -> new AppRedisProperties("", "krikbuzz", "i1", 2000, 15, 5000));

        runner.run(ctx -> {
            assertThat(ctx.getBean(WsEventRelay.class)).isInstanceOf(NoOpWsEventRelay.class);
            assertThat(ctx.getBean(WsEventRelay.class).isEnabled()).isFalse();
        });

        ApplicationContextRunner redisRunner = new ApplicationContextRunner()
                .withUserConfiguration(RedisRelayConfig.class)
                .withBean(ObjectMapper.class, () -> objectMapper)
                .withBean(AppRedisProperties.class, () -> new AppRedisProperties(
                        "redis://127.0.0.1:6399", "krikbuzz", "i1", 2000, 15, 5000
                ))
                .withPropertyValues("app.redis.url=redis://127.0.0.1:6399");

        redisRunner.run(ctx -> {
            WsEventRelay relay = ctx.getBean(WsEventRelay.class);
            assertThat(relay).isInstanceOf(RedisWsEventRelay.class);
            assertThat(relay.isEnabled()).isTrue();
            // Starting against an unreachable Redis must never throw or stall publishing.
            assertThat(relay.isConnected()).isFalse();
            relay.publishBall("demo", sampleBall(1));
        });
    }

    @Test
    void ballsCommentaryAndSummariesReachBothInstancesWithoutSelfEchoOrDuplicates() throws Exception {
        InMemoryBroker broker = new InMemoryBroker();
        InMemoryRelay relay1 = broker.createRelay("app-1");
        InMemoryRelay relay2 = broker.createRelay("app-2");

        MatchService matchService1 = mock(MatchService.class);
        MatchService matchService2 = mock(MatchService.class);
        when(matchService1.getBallsSince(anyString(), anyInt())).thenReturn(new BallsResponse(List.of()));
        when(matchService2.getBallsSince(anyString(), anyInt())).thenReturn(new BallsResponse(List.of()));

        BallWebSocketHub hub1 = new BallWebSocketHub(matchService1, objectMapper, wsProps, relay1);
        BallWebSocketHub hub2 = new BallWebSocketHub(matchService2, objectMapper, wsProps, relay2);
        try {
            CopyOnWriteArrayList<JsonNode> frames1 = new CopyOnWriteArrayList<>();
            CopyOnWriteArrayList<JsonNode> frames2 = new CopyOnWriteArrayList<>();
            hub1.registerAndReplay(mockSession("s1", frames1), "demo", 0);
            hub2.registerAndReplay(mockSession("s2", frames2), "demo", 0);

            awaitCondition(() -> frames1.isEmpty() && frames2.isEmpty(), 500);

            hub1.publishBall("demo", sampleBall(1));
            hub1.publishBall("demo", sampleBall(2));
            hub1.publishCommentary("demo", 2, "Lovely cover drive!");
            hub1.publishInningsSummary("demo", sampleSummary(10L));

            // Wait for live frames on both hubs.
            awaitCondition(() -> frames1.size() == 4 && frames2.size() == 4, 3000);

            assertThat(extractBallSeqs(frames1)).containsExactly(1, 2);
            assertThat(extractBallSeqs(frames2)).containsExactly(1, 2);
            assertThat(extractTypes(frames1)).containsExactly("ball", "ball", "commentary", "innings_summary");
            assertThat(extractTypes(frames2)).containsExactly("ball", "ball", "commentary", "innings_summary");

            // Re-delivering an already-seen ball remotely must be ignored cleanly.
            relay2.injectRemoteBall("demo", sampleBall(2));
            Thread.sleep(100);
            assertThat(extractBallSeqs(frames2)).containsExactly(1, 2);

            // Hub 1 sees remote viewer presence on hub 2.
            awaitCondition(() -> hub1.hasRemoteViewers("demo"), 1000);
        } finally {
            hub1.shutdown();
            hub2.shutdown();
        }
    }

    @Test
    void gapAndReconnectCatchUpRecoverMissedBallsFromDatabaseInStrictOrder() throws Exception {
        InMemoryBroker broker = new InMemoryBroker();
        InMemoryRelay relay1 = broker.createRelay("app-1");
        InMemoryRelay relay2 = broker.createRelay("app-2");

        List<BallResponse> dbBalls = new CopyOnWriteArrayList<>();
        dbBalls.add(sampleBall(1));

        MatchService matchService1 = mock(MatchService.class);
        MatchService matchService2 = mock(MatchService.class);
        when(matchService1.getBallsSince(anyString(), anyInt()))
                .thenAnswer(inv -> ballsAfter(dbBalls, inv.getArgument(1)));
        when(matchService1.getLatestSeq(anyString()))
                .thenAnswer(inv -> dbBalls.isEmpty() ? 0 : dbBalls.getLast().seq());
        when(matchService2.getBallsSince(anyString(), anyInt()))
                .thenAnswer(inv -> ballsAfter(dbBalls, inv.getArgument(1)));
        when(matchService2.getLatestSeq(anyString()))
                .thenAnswer(inv -> dbBalls.isEmpty() ? 0 : dbBalls.getLast().seq());

        BallWebSocketHub hub1 = new BallWebSocketHub(matchService1, objectMapper, wsProps, relay1);
        BallWebSocketHub hub2 = new BallWebSocketHub(matchService2, objectMapper, wsProps, relay2);
        try {
            CopyOnWriteArrayList<JsonNode> frames1 = new CopyOnWriteArrayList<>();
            CopyOnWriteArrayList<JsonNode> frames2 = new CopyOnWriteArrayList<>();
            hub1.registerAndReplay(mockSession("s1", frames1), "demo", 0);
            hub2.registerAndReplay(mockSession("s2", frames2), "demo", 0);

            awaitCondition(() -> extractBallSeqs(frames1).equals(List.of(1))
                    && extractBallSeqs(frames2).equals(List.of(1)), 3000);

            // Simulate Redis going DOWN: hub 1 still commits and serves its local clients.
            broker.setConnected(false);
            BallResponse b2 = sampleBall(2);
            BallResponse b3 = sampleBall(3);
            dbBalls.add(b2);
            hub1.publishBall("demo", b2);
            dbBalls.add(b3);
            hub1.publishBall("demo", b3);

            awaitCondition(() -> extractBallSeqs(frames1).equals(List.of(1, 2, 3)), 3000);
            assertThat(extractBallSeqs(frames2)).containsExactly(1);

            // Redis comes BACK: hub 2 catches up [2, 3] from DB with zero gaps or duplicates.
            broker.setConnected(true);
            awaitCondition(() -> extractBallSeqs(frames2).equals(List.of(1, 2, 3)), 3000);

            // Simulate a dropped single pub/sub frame (4 dropped, 5 arrives) -> gap catch-up fetches [4, 5].
            BallResponse b4 = sampleBall(4);
            BallResponse b5 = sampleBall(5);
            dbBalls.add(b4);
            dbBalls.add(b5);
            relay2.injectRemoteBall("demo", b5);

            awaitCondition(() -> extractBallSeqs(frames2).equals(List.of(1, 2, 3, 4, 5)), 3000);
        } finally {
            hub1.shutdown();
            hub2.shutdown();
        }
    }

    @Test
    void chatRelaysAcrossInstancesDeduplicatesAndCatchesUpAfterDisconnect() throws Exception {
        InMemoryBroker broker = new InMemoryBroker();
        InMemoryRelay relay1 = broker.createRelay("app-1");
        InMemoryRelay relay2 = broker.createRelay("app-2");

        List<ChatMessageResponse> dbChats = new CopyOnWriteArrayList<>();

        ChatWebSocketHub chatHub1 = new ChatWebSocketHub(objectMapper, wsProps, relay1);
        ChatWebSocketHub chatHub2 = new ChatWebSocketHub(objectMapper, wsProps, relay2);
        ChatWebSocketHub.ChatCatchUpProvider provider = new ChatWebSocketHub.ChatCatchUpProvider() {
            @Override
            public long findMaxMessageId(String matchId) {
                return dbChats.stream().mapToLong(ChatMessageResponse::id).max().orElse(0L);
            }

            @Override
            public List<ChatMessageResponse> findMessagesAfter(String matchId, long afterId) {
                return dbChats.stream().filter(m -> m.id() > afterId).toList();
            }
        };
        chatHub1.setCatchUpProvider(provider);
        chatHub2.setCatchUpProvider(provider);

        try {
            CopyOnWriteArrayList<JsonNode> c1 = new CopyOnWriteArrayList<>();
            CopyOnWriteArrayList<JsonNode> c2 = new CopyOnWriteArrayList<>();
            chatHub1.register(mockSession("c1", c1), "demo");
            chatHub2.register(mockSession("c2", c2), "demo");

            // Give async baseline anchor a moment on empty DB.
            Thread.sleep(100);

            ChatMessageResponse m1 = sampleChat(1L, "Hello from app-1");
            dbChats.add(m1);
            chatHub1.publishChatMessage(m1);
            awaitCondition(() -> extractChatIds(c1).equals(List.of(1L))
                    && extractChatIds(c2).equals(List.of(1L)), 3000);

            // Duplicate delivery must be ignored.
            relay2.injectRemoteChat(m1);
            Thread.sleep(100);
            assertThat(extractChatIds(c2)).containsExactly(1L);

            // Redis goes down; chat messages 2 and 3 persist and appear locally on app-1.
            broker.setConnected(false);
            ChatMessageResponse m2 = sampleChat(2L, "Missed during outage");
            ChatMessageResponse m3 = sampleChat(3L, "Also during outage");
            dbChats.add(m2);
            dbChats.add(m3);
            chatHub1.publishChatMessage(m2);
            chatHub1.publishChatMessage(m3);
            awaitCondition(() -> extractChatIds(c1).equals(List.of(1L, 2L, 3L)), 3000);
            assertThat(extractChatIds(c2)).containsExactly(1L);

            // Redis returns -> app-2 catches up [2, 3] with zero duplicates.
            broker.setConnected(true);
            awaitCondition(() -> extractChatIds(c2).equals(List.of(1L, 2L, 3L)), 3000);
        } finally {
            chatHub1.shutdown();
            chatHub2.shutdown();
        }
    }

    private static BallsResponse ballsAfter(List<BallResponse> dbBalls, int since) {
        return new BallsResponse(dbBalls.stream().filter(b -> b.seq() > since).toList());
    }

    private static List<Integer> extractBallSeqs(List<JsonNode> frames) {
        List<Integer> seqs = new ArrayList<>();
        for (JsonNode n : frames) {
            if ("ball".equals(n.path("type").asString())) {
                seqs.add(n.path("seq").asInt());
            }
        }
        return seqs;
    }

    private static List<String> extractTypes(List<JsonNode> frames) {
        List<String> types = new ArrayList<>();
        for (JsonNode n : frames) {
            types.add(n.path("type").asString());
        }
        return types;
    }

    private static List<Long> extractChatIds(List<JsonNode> frames) {
        List<Long> ids = new ArrayList<>();
        for (JsonNode n : frames) {
            if ("chat".equals(n.path("type").asString())) {
                ids.add(n.path("id").asLong());
            }
        }
        return ids;
    }

    private WebSocketSession mockSession(String id, CopyOnWriteArrayList<JsonNode> received) throws IOException {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        org.mockito.Mockito.doAnswer(inv -> {
            WebSocketMessage<?> msg = inv.getArgument(0);
            received.add(objectMapper.readTree(((TextMessage) msg).getPayload()));
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(WebSocketMessage.class));
        return session;
    }

    private static BallResponse sampleBall(int seq) {
        return new BallResponse(
                seq, 1, 1, 0, seq, "0." + seq,
                "Batter", "NonStriker", "Bowler",
                1, 0, null, true, false, null, null,
                "Ball " + seq, Instant.now()
        );
    }

    private static InningsSummaryDto sampleSummary(long id) {
        return new InningsSummaryDto(
                id, "demo", 1, 1, "Team A", "Team B",
                150, 5, "20.0", "Summary text",
                List.of("H1", "H2", "H3"), "TEMPLATE", Instant.now()
        );
    }

    private static ChatMessageResponse sampleChat(long id, String text) {
        return new ChatMessageResponse(id, "demo", 10L, "Fan", text, Instant.now());
    }

    private static void awaitCondition(java.util.function.BooleanSupplier cond, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(20);
        }
        assertThat(cond.getAsBoolean()).isTrue();
    }

    private static final class InMemoryBroker {
        private final AtomicBoolean connected = new AtomicBoolean(true);
        private final List<InMemoryRelay> relays = new CopyOnWriteArrayList<>();

        InMemoryRelay createRelay(String instanceId) {
            InMemoryRelay relay = new InMemoryRelay(this, instanceId);
            relays.add(relay);
            return relay;
        }

        void setConnected(boolean up) {
            boolean prev = connected.getAndSet(up);
            if (prev != up) {
                for (InMemoryRelay relay : relays) {
                    if (up) {
                        relay.fireReconnected();
                    } else {
                        relay.fireDisconnected();
                    }
                }
            }
        }
    }

    private static final class InMemoryRelay implements WsEventRelay {
        private final InMemoryBroker broker;
        private final String instanceId;
        private final List<MatchEventListener> matchListeners = new CopyOnWriteArrayList<>();
        private final List<ChatEventListener> chatListeners = new CopyOnWriteArrayList<>();
        private final List<SummaryReconnectListener> summaryListeners = new CopyOnWriteArrayList<>();
        private final java.util.concurrent.ConcurrentHashMap<String, Boolean> remoteViewers =
                new java.util.concurrent.ConcurrentHashMap<>();

        InMemoryRelay(InMemoryBroker broker, String instanceId) {
            this.broker = broker;
            this.instanceId = instanceId;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isConnected() {
            return broker.connected.get();
        }

        @Override
        public String instanceId() {
            return instanceId;
        }

        @Override
        public void publishBall(String matchId, BallResponse ball) {
            if (!broker.connected.get()) {
                return;
            }
            for (InMemoryRelay target : broker.relays) {
                if (!target.instanceId.equals(instanceId)) {
                    target.injectRemoteBall(matchId, ball);
                }
            }
        }

        @Override
        public void publishCommentary(String matchId, int ballSeq, String commentary) {
            if (!broker.connected.get()) {
                return;
            }
            for (InMemoryRelay target : broker.relays) {
                if (!target.instanceId.equals(instanceId)) {
                    for (MatchEventListener l : target.matchListeners) {
                        l.onRemoteCommentary(matchId, ballSeq, commentary);
                    }
                }
            }
        }

        @Override
        public void publishInningsSummary(String matchId, InningsSummaryDto summary) {
            if (!broker.connected.get()) {
                return;
            }
            for (InMemoryRelay target : broker.relays) {
                if (!target.instanceId.equals(instanceId)) {
                    for (SummaryReconnectListener s : target.summaryListeners) {
                        s.onRemoteInningsSummarySeen(matchId, summary);
                    }
                    for (MatchEventListener l : target.matchListeners) {
                        l.onRemoteInningsSummary(matchId, summary);
                    }
                }
            }
        }

        @Override
        public void publishChatMessage(ChatMessageResponse message) {
            if (!broker.connected.get()) {
                return;
            }
            for (InMemoryRelay target : broker.relays) {
                if (!target.instanceId.equals(instanceId)) {
                    target.injectRemoteChat(message);
                }
            }
        }

        @Override
        public void publishPresence(String matchId, int viewerCount) {
            if (!broker.connected.get()) {
                return;
            }
            for (InMemoryRelay target : broker.relays) {
                if (!target.instanceId.equals(instanceId)) {
                    if (viewerCount > 0) {
                        target.remoteViewers.put(matchId, Boolean.TRUE);
                    } else {
                        target.remoteViewers.remove(matchId);
                    }
                }
            }
        }

        @Override
        public boolean hasRemoteViewers(String matchId) {
            return Boolean.TRUE.equals(remoteViewers.get(matchId));
        }

        @Override
        public void registerMatchListener(MatchEventListener listener) {
            matchListeners.add(listener);
        }

        @Override
        public void registerChatListener(ChatEventListener listener) {
            chatListeners.add(listener);
        }

        @Override
        public void registerSummaryListener(SummaryReconnectListener listener) {
            summaryListeners.add(listener);
        }

        @Override
        public void setLocalPresenceSupplier(Supplier<Map<String, Integer>> supplier) {
        }

        void injectRemoteBall(String matchId, BallResponse ball) {
            for (MatchEventListener l : matchListeners) {
                l.onRemoteBall(matchId, ball);
            }
        }

        void injectRemoteChat(ChatMessageResponse chat) {
            for (ChatEventListener l : chatListeners) {
                l.onRemoteChatMessage(chat);
            }
        }

        void fireDisconnected() {
            matchListeners.forEach(MatchEventListener::onRelayDisconnected);
            chatListeners.forEach(ChatEventListener::onRelayDisconnected);
        }

        void fireReconnected() {
            matchListeners.forEach(MatchEventListener::onRelayReconnected);
            chatListeners.forEach(ChatEventListener::onRelayReconnected);
            summaryListeners.forEach(SummaryReconnectListener::onRelayReconnected);
        }
    }
}
