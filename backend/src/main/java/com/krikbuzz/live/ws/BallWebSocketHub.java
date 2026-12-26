package com.krikbuzz.live.ws;

import com.krikbuzz.live.ai.AiDtos.CommentaryWsMessage;
import com.krikbuzz.live.ai.AiDtos.InningsSummaryDto;
import com.krikbuzz.live.ai.AiDtos.InningsSummaryWsMessage;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchDtos.BallWsMessage;
import com.krikbuzz.live.match.MatchService;
import com.krikbuzz.live.redis.NoOpWsEventRelay;
import com.krikbuzz.live.redis.WsEventRelay;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-memory WebSocket fan-out hub with gap-free, duplicate-free replay-to-live handoff
 * and strict per-session send isolation.
 */
@Component
public class BallWebSocketHub {

    private static final Logger log = LoggerFactory.getLogger(BallWebSocketHub.class);
    private static final int DRAIN_BATCH_SIZE = 16;

    private final MatchService matchService;
    private final ObjectMapper objectMapper;
    private final AppWebSocketProperties properties;
    private final WsEventRelay eventRelay;

    private final ConcurrentHashMap<String, MatchState> matchStates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClientSession> sessionsById = new ConcurrentHashMap<>();
    private final ExecutorService sendExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public BallWebSocketHub(
            MatchService matchService,
            ObjectMapper objectMapper,
            AppWebSocketProperties properties
    ) {
        this(matchService, objectMapper, properties, NoOpWsEventRelay.INSTANCE);
    }

    @Autowired
    public BallWebSocketHub(
            MatchService matchService,
            ObjectMapper objectMapper,
            AppWebSocketProperties properties,
            WsEventRelay eventRelay
    ) {
        this.matchService = matchService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.eventRelay = eventRelay == null ? NoOpWsEventRelay.INSTANCE : eventRelay;

        this.eventRelay.setLocalPresenceSupplier(this::getActiveMatchesWithCounts);
        this.eventRelay.registerMatchListener(new WsEventRelay.MatchEventListener() {
            @Override
            public void onRemoteBall(String matchId, BallResponse ball) {
                handleRemoteBall(matchId, ball);
            }

            @Override
            public void onRemoteCommentary(String matchId, int ballSeq, String commentary) {
                publishCommentaryLocal(matchId, ballSeq, commentary);
            }

            @Override
            public void onRemoteInningsSummary(String matchId, InningsSummaryDto summary) {
                publishInningsSummaryLocal(matchId, summary);
            }

            @Override
            public void onRelayReconnected() {
                catchUpAllSubscribedMatches();
            }
        });
    }

    /**
     * Registers the session in REPLAYING mode BEFORE querying the database, then replays all
     * balls with seq > since in order, drains any live balls buffered during replay without
     * gaps or duplicates, and transitions cleanly to LIVE mode.
     *
     * When the caller is already at the live edge (since == lastPublishedSeq), transitions
     * directly to LIVE under the per-match lock without hitting the database.
     */
    public void registerAndReplay(WebSocketSession rawSession, String matchId, int since) {
        WebSocketSession guardedSession = wrapSession(rawSession);
        ClientSession client = new ClientSession(
                rawSession.getId(),
                rawSession,
                guardedSession,
                matchId,
                since,
                properties.maxQueueMessages(),
                properties.maxQueueBytes(),
                properties.maxPendingLiveMessages()
        );

        sessionsById.put(client.id, client);
        MatchState state = matchStates.computeIfAbsent(matchId, ignored -> new MatchState());
        boolean liveEdgeFastPath;
        boolean becameActive;
        synchronized (state.lock) {
            becameActive = state.subscribers.isEmpty();
            state.subscribers.add(client);
            liveEdgeFastPath = state.lastPublishedSeq >= 0 && since == state.lastPublishedSeq;
            if (liveEdgeFastPath) {
                client.finishReplay(List.of());
            }
        }
        if (becameActive && eventRelay.isEnabled()) {
            eventRelay.publishPresence(matchId, 1);
        }
        if (liveEdgeFastPath) {
            return;
        }

        // Perform DB replay on a virtual thread so container handshake threads are never blocked.
        sendExecutor.execute(() -> {
            try {
                List<BallResponse> missed = matchService.getBallsSince(matchId, since).balls();
                if (eventRelay.isEnabled()) {
                    int anchorSeq = missed.isEmpty()
                            ? matchService.getLatestSeq(matchId)
                            : missed.getLast().seq();
                    synchronized (state.lock) {
                        if (anchorSeq > state.lastPublishedSeq) {
                            state.lastPublishedSeq = anchorSeq;
                        }
                    }
                }
                List<QueuedMessage> replayMessages = new ArrayList<>(missed.size());
                for (BallResponse ball : missed) {
                    replayMessages.add(serialize(matchId, ball));
                }
                if (client.finishReplay(replayMessages)) {
                    scheduleDrain(client);
                } else {
                    evictAndClose(client, CloseStatus.POLICY_VIOLATION, "Replay queue limit exceeded");
                }
            } catch (Exception ex) {
                log.warn("Failed to replay balls for match '{}' (session={}): {}",
                        matchId, client.id, ex.getMessage());
                evictAndClose(client, CloseStatus.SERVER_ERROR, "Replay failed");
            }
        });
    }

    /**
     * Publishes a committed delivery to all local live subscribers and relays it across
     * instances when Redis pub/sub is enabled.
     */
    public void publishBall(String matchId, BallResponse ball) {
        publishBallLocal(matchId, ball, false);
        eventRelay.publishBall(matchId, ball);
    }

    /**
     * Publishes a committed delivery strictly to local subscribers on this instance.
     * Deduplicates against lastPublishedSeq so remote relay and catch-up paths never duplicate.
     */
    public void publishBallLocal(String matchId, BallResponse ball) {
        publishBallLocal(matchId, ball, true);
    }

    private void publishBallLocal(String matchId, BallResponse ball, boolean deduplicate) {
        MatchState state = matchStates.computeIfAbsent(matchId, ignored -> new MatchState());
        QueuedMessage message = null;
        List<Eviction> evictions = null;
        long maxSendNanos = properties.sendTimeLimitMs() * 1_000_000L;
        long nowNanos = System.nanoTime();

        synchronized (state.lock) {
            if (deduplicate && state.lastPublishedSeq >= 0 && ball.seq() <= state.lastPublishedSeq) {
                return;
            }
            if (deduplicate) {
                if (ball.seq() > state.lastPublishedSeq) {
                    state.lastPublishedSeq = ball.seq();
                }
            } else {
                state.lastPublishedSeq = ball.seq();
            }
            if (state.subscribers.isEmpty()) {
                return;
            }
            // Serialize once per ball and reuse the immutable TextMessage frame for every client.
            message = serialize(matchId, ball);
            for (ClientSession client : state.subscribers) {
                if (client.isSendStalled(nowNanos, maxSendNanos)) {
                    if (evictions == null) {
                        evictions = new ArrayList<>();
                    }
                    evictions.add(new Eviction(client, CloseStatus.SESSION_NOT_RELIABLE,
                            "Per-session send time limit exceeded"));
                    continue;
                }
                EnqueueResult result = client.onLiveBall(message);
                switch (result) {
                    case ENQUEUED -> scheduleDrain(client);
                    case BUFFERED, IGNORED -> {
                        // Buffered while replaying, duplicate, or already closed
                    }
                    case OVERFLOW -> {
                        if (evictions == null) {
                            evictions = new ArrayList<>();
                        }
                        evictions.add(new Eviction(client, CloseStatus.POLICY_VIOLATION,
                                "Slow consumer queue limit exceeded"));
                    }
                }
            }
        }

        if (evictions != null) {
            for (Eviction eviction : evictions) {
                evictAndClose(eviction.client(), eviction.status(), eviction.reason());
            }
        }
    }

    private void handleRemoteBall(String matchId, BallResponse ball) {
        MatchState state = matchStates.computeIfAbsent(matchId, ignored -> new MatchState());
        boolean triggerCatchUp = false;
        synchronized (state.lock) {
            int lastSeq = state.lastPublishedSeq;
            if (lastSeq >= 0 && ball.seq() <= lastSeq) {
                return;
            }
            if (!state.subscribers.isEmpty() && lastSeq >= 0 && ball.seq() > lastSeq + 1) {
                triggerCatchUp = true;
            } else if (!state.subscribers.isEmpty() && state.catchUpScheduled.get()) {
                state.catchUpRequestedAgain.set(true);
                return;
            }
        }

        if (triggerCatchUp) {
            scheduleCatchUp(matchId);
            return;
        }
        publishBallLocal(matchId, ball, true);
    }

    private void catchUpAllSubscribedMatches() {
        for (Map.Entry<String, MatchState> entry : matchStates.entrySet()) {
            MatchState state = entry.getValue();
            boolean hasSubscribers;
            synchronized (state.lock) {
                hasSubscribers = !state.subscribers.isEmpty();
            }
            if (hasSubscribers) {
                scheduleCatchUp(entry.getKey());
            }
        }
    }

    private void scheduleCatchUp(String matchId) {
        MatchState state = matchStates.get(matchId);
        if (state == null) {
            return;
        }
        if (!state.catchUpScheduled.compareAndSet(false, true)) {
            state.catchUpRequestedAgain.set(true);
            return;
        }
        sendExecutor.execute(() -> runCatchUpLoop(matchId, state));
    }

    private void runCatchUpLoop(String matchId, MatchState state) {
        try {
            do {
                state.catchUpRequestedAgain.set(false);
                int since;
                synchronized (state.lock) {
                    if (state.subscribers.isEmpty()) {
                        return;
                    }
                    since = state.lastPublishedSeq;
                }
                if (since < 0) {
                    return;
                }
                List<BallResponse> missed = matchService.getBallsSince(matchId, since).balls();
                for (BallResponse ball : missed) {
                    publishBallLocal(matchId, ball, true);
                }
            } while (state.catchUpRequestedAgain.get());
        } catch (Exception ex) {
            log.warn("Failed to catch up missed balls for match '{}': {}", matchId, ex.getMessage());
        } finally {
            state.catchUpScheduled.set(false);
            if (state.catchUpRequestedAgain.get()) {
                boolean hasSubscribers;
                synchronized (state.lock) {
                    hasSubscribers = !state.subscribers.isEmpty();
                }
                if (hasSubscribers) {
                    scheduleCatchUp(matchId);
                }
            }
        }
    }

    /**
     * Publishes an async AI commentary upgrade to local and remote live viewers without
     * affecting ball replay sequence numbers.
     */
    public void publishCommentary(String matchId, int ballSeq, String commentary) {
        publishCommentaryLocal(matchId, ballSeq, commentary);
        eventRelay.publishCommentary(matchId, ballSeq, commentary);
    }

    public void publishCommentaryLocal(String matchId, int ballSeq, String commentary) {
        CommentaryWsMessage payload = CommentaryWsMessage.upgraded(matchId, ballSeq, commentary);
        publishLiveUpdate(matchId, serializeUpdate(payload));
    }

    /**
     * Publishes a completed innings AI summary to local and remote live viewers without
     * affecting ball replay sequence numbers.
     */
    public void publishInningsSummary(String matchId, InningsSummaryDto summary) {
        publishInningsSummaryLocal(matchId, summary);
        eventRelay.publishInningsSummary(matchId, summary);
    }

    public void publishInningsSummaryLocal(String matchId, InningsSummaryDto summary) {
        InningsSummaryWsMessage payload = InningsSummaryWsMessage.of(matchId, summary);
        publishLiveUpdate(matchId, serializeUpdate(payload));
    }

    private void publishLiveUpdate(String matchId, QueuedMessage message) {
        MatchState state = matchStates.get(matchId);
        if (state == null) {
            return;
        }
        List<Eviction> evictions = null;
        long maxSendNanos = properties.sendTimeLimitMs() * 1_000_000L;
        long nowNanos = System.nanoTime();

        synchronized (state.lock) {
            if (state.subscribers.isEmpty()) {
                return;
            }
            for (ClientSession client : state.subscribers) {
                if (client.isSendStalled(nowNanos, maxSendNanos)) {
                    if (evictions == null) {
                        evictions = new ArrayList<>();
                    }
                    evictions.add(new Eviction(client, CloseStatus.SESSION_NOT_RELIABLE,
                            "Per-session send time limit exceeded"));
                    continue;
                }
                EnqueueResult result = client.onLiveUpdate(message);
                switch (result) {
                    case ENQUEUED -> scheduleDrain(client);
                    case BUFFERED, IGNORED -> {
                        // Skipped while replaying or already closed
                    }
                    case OVERFLOW -> {
                        if (evictions == null) {
                            evictions = new ArrayList<>();
                        }
                        evictions.add(new Eviction(client, CloseStatus.POLICY_VIOLATION,
                                "Slow consumer queue limit exceeded"));
                    }
                }
            }
        }

        if (evictions != null) {
            for (Eviction eviction : evictions) {
                evictAndClose(eviction.client(), eviction.status(), eviction.reason());
            }
        }
    }

    public void removeSession(String sessionId, CloseStatus status) {
        ClientSession client = sessionsById.remove(sessionId);
        if (client == null) {
            return;
        }
        detachFromMatch(client);
        client.closeState();
        log.debug("Cleaned up WebSocket session {} for match '{}' (status={})",
                sessionId, client.matchId, status);
    }

    public int getActiveSessionCount() {
        return sessionsById.size();
    }

    public int getActiveSessionCount(String matchId) {
        MatchState state = matchStates.get(matchId);
        if (state == null) {
            return 0;
        }
        synchronized (state.lock) {
            return state.subscribers.size();
        }
    }

    public boolean hasRemoteViewers(String matchId) {
        return eventRelay.hasRemoteViewers(matchId);
    }

    public Map<String, Integer> getActiveMatchesWithCounts() {
        Map<String, Integer> active = new HashMap<>();
        for (Map.Entry<String, MatchState> entry : matchStates.entrySet()) {
            MatchState state = entry.getValue();
            int count;
            synchronized (state.lock) {
                count = state.subscribers.size();
            }
            if (count > 0) {
                active.put(entry.getKey(), count);
            }
        }
        return active;
    }

    void closeQuietly(WebSocketSession session, CloseStatus status) {
        sendExecutor.execute(() -> {
            try {
                if (session.isOpen()) {
                    session.close(status);
                }
            } catch (Exception ignored) {
                // Best-effort close
            }
        });
    }

    @PreDestroy
    public void shutdown() {
        List<ClientSession> snapshot = new ArrayList<>(sessionsById.values());
        for (ClientSession client : snapshot) {
            evictAndClose(client, CloseStatus.GOING_AWAY, "Server shutting down");
        }
        sendExecutor.shutdownNow();
    }

    private WebSocketSession wrapSession(WebSocketSession session) {
        if (session instanceof ConcurrentWebSocketSessionDecorator) {
            return session;
        }
        return new ConcurrentWebSocketSessionDecorator(
                session,
                properties.sendTimeLimitMs(),
                properties.bufferSizeLimitBytes()
        );
    }

    private QueuedMessage serialize(String matchId, BallResponse ball) {
        BallWsMessage payload = BallWsMessage.from(matchId, ball);
        String json = objectMapper.writeValueAsString(payload);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        return new QueuedMessage(ball.seq(), new TextMessage(json), bytes);
    }

    private QueuedMessage serializeUpdate(Object payload) {
        String json = objectMapper.writeValueAsString(payload);
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        return new QueuedMessage(-1, new TextMessage(json), bytes);
    }

    private void detachFromMatch(ClientSession client) {
        MatchState state = matchStates.get(client.matchId);
        if (state == null) {
            return;
        }
        boolean becameEmpty;
        synchronized (state.lock) {
            boolean removed = state.subscribers.remove(client);
            becameEmpty = removed && state.subscribers.isEmpty();
        }
        if (becameEmpty && eventRelay.isEnabled()) {
            eventRelay.publishPresence(client.matchId, 0);
        }
    }

    private void evictAndClose(ClientSession client, CloseStatus status, String reason) {
        ClientSession removed = sessionsById.remove(client.id);
        detachFromMatch(client);
        boolean newlyClosed = client.closeState();
        if (removed != null || newlyClosed) {
            log.debug("Evicting WebSocket session {} for match '{}': {}", client.id, client.matchId, reason);
            // Close the raw session directly so a stalled sendMessage() inside the decorator cannot block close().
            closeQuietly(client.rawSession, status);
        }
    }

    private void scheduleDrain(ClientSession client) {
        if (client.isClosed()) {
            return;
        }
        if (!client.draining.compareAndSet(false, true)) {
            return;
        }
        try {
            sendExecutor.execute(() -> drainLoop(client));
        } catch (Exception ex) {
            client.draining.set(false);
            evictAndClose(client, CloseStatus.SERVER_ERROR, "Send executor unavailable");
        }
    }

    private void drainLoop(ClientSession client) {
        try {
            int sentInSlice = 0;
            while (sentInSlice < DRAIN_BATCH_SIZE) {
                if (client.isClosed() || !client.session.isOpen()) {
                    evictAndClose(client, CloseStatus.GOING_AWAY, "Session closed");
                    return;
                }
                QueuedMessage next = client.pollNext();
                if (next == null) {
                    break;
                }
                client.markSendStarted();
                try {
                    client.session.sendMessage(next.frame());
                } finally {
                    client.markSendFinished();
                }
                sentInSlice++;
            }
        } catch (Exception ex) {
            evictAndClose(client, CloseStatus.SESSION_NOT_RELIABLE, "Send failed: " + ex.getMessage());
            return;
        } finally {
            client.draining.set(false);
        }

        if (!client.isClosed() && client.hasQueuedMessages()) {
            scheduleDrain(client);
        }
    }

    private enum Phase {
        REPLAYING,
        LIVE,
        CLOSED
    }

    private enum EnqueueResult {
        ENQUEUED,
        BUFFERED,
        IGNORED,
        OVERFLOW
    }

    private record QueuedMessage(int seq, TextMessage frame, int byteSize) {
    }

    private record Eviction(ClientSession client, CloseStatus status, String reason) {
    }

    private static final class MatchState {
        final Object lock = new Object();
        final Set<ClientSession> subscribers = ConcurrentHashMap.newKeySet();
        int lastPublishedSeq = -1;
        final AtomicBoolean catchUpScheduled = new AtomicBoolean(false);
        final AtomicBoolean catchUpRequestedAgain = new AtomicBoolean(false);
    }

    private static final class ClientSession {
        final String id;
        final WebSocketSession rawSession;
        final WebSocketSession session;
        final String matchId;
        final AtomicBoolean draining = new AtomicBoolean(false);
        private volatile long sendStartedAtNanos = 0L;

        private final int maxQueueMessages;
        private final int maxQueueBytes;
        private final int maxPendingLiveMessages;

        private final Object lock = new Object();
        private volatile Phase phase = Phase.REPLAYING;
        private int lastEnqueuedSeq;
        private final List<QueuedMessage> pendingLive = new ArrayList<>();
        private final Deque<QueuedMessage> sendQueue = new ArrayDeque<>();
        private int queuedBytes = 0;

        ClientSession(
                String id,
                WebSocketSession rawSession,
                WebSocketSession session,
                String matchId,
                int since,
                int maxQueueMessages,
                int maxQueueBytes,
                int maxPendingLiveMessages
        ) {
            this.id = id;
            this.rawSession = rawSession;
            this.session = session;
            this.matchId = matchId;
            this.lastEnqueuedSeq = since;
            this.maxQueueMessages = maxQueueMessages;
            this.maxQueueBytes = maxQueueBytes;
            this.maxPendingLiveMessages = maxPendingLiveMessages;
        }

        EnqueueResult onLiveBall(QueuedMessage message) {
            synchronized (lock) {
                if (phase == Phase.CLOSED) {
                    return EnqueueResult.IGNORED;
                }
                if (phase == Phase.REPLAYING) {
                    if (pendingLive.size() >= maxPendingLiveMessages) {
                        return EnqueueResult.OVERFLOW;
                    }
                    pendingLive.add(message);
                    return EnqueueResult.BUFFERED;
                }
                if (message.seq() <= lastEnqueuedSeq) {
                    return EnqueueResult.IGNORED;
                }
                if (!enqueueLocked(message)) {
                    return EnqueueResult.OVERFLOW;
                }
                lastEnqueuedSeq = message.seq();
                return EnqueueResult.ENQUEUED;
            }
        }

        EnqueueResult onLiveUpdate(QueuedMessage message) {
            synchronized (lock) {
                if (phase != Phase.LIVE) {
                    return EnqueueResult.IGNORED;
                }
                if (!enqueueLocked(message)) {
                    return EnqueueResult.OVERFLOW;
                }
                return EnqueueResult.ENQUEUED;
            }
        }

        boolean finishReplay(List<QueuedMessage> replayMessages) {
            synchronized (lock) {
                if (phase == Phase.CLOSED) {
                    return true;
                }
                for (QueuedMessage msg : replayMessages) {
                    if (msg.seq() <= lastEnqueuedSeq) {
                        continue;
                    }
                    if (!enqueueLocked(msg)) {
                        return false;
                    }
                    lastEnqueuedSeq = msg.seq();
                }

                if (!pendingLive.isEmpty()) {
                    pendingLive.sort(Comparator.comparingInt(QueuedMessage::seq));
                    for (QueuedMessage msg : pendingLive) {
                        if (msg.seq() <= lastEnqueuedSeq) {
                            continue;
                        }
                        if (!enqueueLocked(msg)) {
                            return false;
                        }
                        lastEnqueuedSeq = msg.seq();
                    }
                    pendingLive.clear();
                }

                phase = Phase.LIVE;
                return true;
            }
        }

        private boolean enqueueLocked(QueuedMessage message) {
            if (sendQueue.size() >= maxQueueMessages || (queuedBytes + message.byteSize()) > maxQueueBytes) {
                return false;
            }
            sendQueue.addLast(message);
            queuedBytes += message.byteSize();
            return true;
        }

        QueuedMessage pollNext() {
            synchronized (lock) {
                QueuedMessage msg = sendQueue.pollFirst();
                if (msg != null) {
                    queuedBytes -= msg.byteSize();
                }
                return msg;
            }
        }

        boolean hasQueuedMessages() {
            synchronized (lock) {
                return !sendQueue.isEmpty();
            }
        }

        boolean isClosed() {
            return phase == Phase.CLOSED;
        }

        void markSendStarted() {
            this.sendStartedAtNanos = System.nanoTime();
        }

        void markSendFinished() {
            this.sendStartedAtNanos = 0L;
        }

        boolean isSendStalled(long nowNanos, long maxSendNanos) {
            long started = this.sendStartedAtNanos;
            return started > 0L && (nowNanos - started) > maxSendNanos;
        }

        boolean closeState() {
            synchronized (lock) {
                if (phase == Phase.CLOSED) {
                    return false;
                }
                phase = Phase.CLOSED;
                pendingLive.clear();
                sendQueue.clear();
                queuedBytes = 0;
                return true;
            }
        }
    }
}
