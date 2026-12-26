package com.krikbuzz.live.redis;

import com.krikbuzz.live.ai.AiDtos.InningsSummaryDto;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisChannelHandler;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionStateListener;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.Delay;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import tools.jackson.databind.ObjectMapper;

import java.net.SocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Lettuce-backed Redis pub/sub relay for multi-instance WebSocket fan-out.
 *
 * Design guarantees:
 * - Only instantiated when REDIS_URL is set.
 * - Never blocks callers or crashes startup when Redis is unavailable.
 * - Rejects commands immediately while disconnected (fail-fast, bounded memory).
 * - Automatically retries initial connection, re-subscribes on reconnect, and notifies
 *   hubs to catch up missed events from PostgreSQL (authoritative source of truth).
 * - Processes match events and chat events on separate FIFO single-thread executors
 *   so chat traffic never stalls or reorders ball deliveries.
 */
public class RedisWsEventRelay implements WsEventRelay {

    private static final Logger log = LoggerFactory.getLogger(RedisWsEventRelay.class);
    private static final long WARN_LOG_INTERVAL_MS = 10_000L;

    private final AppRedisProperties properties;
    private final ObjectMapper objectMapper;
    private final String instanceId;
    private final String matchChannel;
    private final String chatChannel;
    private final long presenceTtlMs;

    private final List<MatchEventListener> matchListeners = new CopyOnWriteArrayList<>();
    private final List<ChatEventListener> chatListeners = new CopyOnWriteArrayList<>();
    private final List<SummaryReconnectListener> summaryListeners = new CopyOnWriteArrayList<>();
    private volatile Supplier<Map<String, Integer>> localPresenceSupplier = Map::of;

    // matchId -> (remoteInstanceId -> expiresAtEpochMs)
    private final ConcurrentHashMap<String, ConcurrentHashMap<String, Long>> remoteViewerExpiries =
            new ConcurrentHashMap<>();

    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicBoolean initialized = new AtomicBoolean(false);
    private final AtomicBoolean pubConnected = new AtomicBoolean(false);
    private final AtomicBoolean subConnected = new AtomicBoolean(false);
    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private final AtomicLong lastPublishWarnMs = new AtomicLong(0L);
    private final AtomicLong lastConnectWarnMs = new AtomicLong(0L);

    private final ScheduledExecutorService maintenanceExecutor;
    private final ExecutorService matchDispatchExecutor;
    private final ExecutorService chatDispatchExecutor;
    private final ExecutorService lifecycleExecutor = Executors.newVirtualThreadPerTaskExecutor();

    private volatile RedisClient redisClient;
    private volatile StatefulRedisConnection<String, String> pubConnection;
    private volatile StatefulRedisPubSubConnection<String, String> subConnection;

    public RedisWsEventRelay(AppRedisProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.instanceId = properties.instanceId().isBlank()
                ? UUID.randomUUID().toString()
                : properties.instanceId();
        this.matchChannel = properties.matchEventsChannel();
        this.chatChannel = properties.chatEventsChannel();
        this.presenceTtlMs = properties.presenceTtlSeconds() * 1000L;

        this.maintenanceExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "redis-relay-maint");
            t.setDaemon(true);
            return t;
        });
        this.matchDispatchExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "redis-relay-match");
            t.setDaemon(true);
            return t;
        });
        this.chatDispatchExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "redis-relay-chat");
            t.setDaemon(true);
            return t;
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (shuttingDown.get()) {
            return;
        }
        // Attempt initial connection asynchronously so startup is never blocked if Redis is down.
        lifecycleExecutor.execute(this::ensureConnected);
        long heartbeatMs = properties.presenceHeartbeatMs();
        maintenanceExecutor.scheduleWithFixedDelay(
                this::maintenanceTick,
                Math.min(properties.reconnectIntervalMs(), heartbeatMs),
                Math.min(properties.reconnectIntervalMs(), heartbeatMs),
                TimeUnit.MILLISECONDS
        );
    }

    private long lastHeartbeatSentMs = 0L;

    private void maintenanceTick() {
        if (shuttingDown.get()) {
            return;
        }
        if (!initialized.get()) {
            ensureConnected();
            return;
        }
        if (!subConnected.get()) {
            StatefulRedisPubSubConnection<String, String> sub = this.subConnection;
            if (sub != null && sub.isOpen()) {
                lifecycleExecutor.execute(() -> handleSubReconnected(sub, null));
            }
        }
        pruneExpiredPresence();
        long now = System.currentTimeMillis();
        if (pubConnected.get() && (now - lastHeartbeatSentMs) >= properties.presenceHeartbeatMs()) {
            lastHeartbeatSentMs = now;
            broadcastLocalPresence();
        }
    }

    void ensureConnected() {
        if (shuttingDown.get() || initialized.get() || !connecting.compareAndSet(false, true)) {
            return;
        }
        RedisClient client = null;
        StatefulRedisConnection<String, String> pub = null;
        StatefulRedisPubSubConnection<String, String> sub = null;
        try {
            RedisURI uri = RedisURI.create(properties.url().trim());
            uri.setTimeout(Duration.ofSeconds(2));

            ClientResources resources = ClientResources.builder()
                    .reconnectDelay(Delay.exponential(
                            Duration.ofMillis(100),
                            Duration.ofSeconds(2),
                            2,
                            TimeUnit.MILLISECONDS
                    ))
                    .build();

            client = RedisClient.create(resources, uri);
            client.setOptions(ClientOptions.builder()
                    .autoReconnect(true)
                    .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                    .socketOptions(SocketOptions.builder()
                            .connectTimeout(Duration.ofSeconds(2))
                            .keepAlive(true)
                            .build())
                    .timeoutOptions(TimeoutOptions.enabled(Duration.ofSeconds(2)))
                    .build());

            pub = client.connect();
            sub = client.connectPubSub();

            sub.addListener(new RedisPubSubAdapter<>() {
                @Override
                public void message(String channel, String message) {
                    onRawMessage(channel, message);
                }
            });

            StatefulRedisPubSubConnection<String, String> subRef = sub;
            pub.addListener(new RedisConnectionStateListener() {
                @Override
                public void onRedisConnected(RedisChannelHandler<?, ?> connection, SocketAddress socketAddress) {
                    pubConnected.set(true);
                    if (initialized.get()) {
                        log.info("Redis publish connection restored ({})", socketAddress);
                        lifecycleExecutor.execute(() -> broadcastLocalPresence());
                    }
                }

                @Override
                public void onRedisDisconnected(RedisChannelHandler<?, ?> connection) {
                    boolean wasConnected = pubConnected.getAndSet(false);
                    if (wasConnected && !shuttingDown.get()) {
                        log.warn("Redis publish connection lost; continuing with local fan-out only");
                    }
                }

                @Override
                public void onRedisExceptionCaught(RedisChannelHandler<?, ?> connection, Throwable cause) {
                    logWarnRateLimited(lastConnectWarnMs, "Redis publish connection error: {}", cause.getMessage());
                }
            });

            sub.addListener(new RedisConnectionStateListener() {
                @Override
                public void onRedisConnected(RedisChannelHandler<?, ?> connection, SocketAddress socketAddress) {
                    if (!initialized.get()) {
                        return;
                    }
                    lifecycleExecutor.execute(() -> handleSubReconnected(subRef, socketAddress));
                }

                @Override
                public void onRedisDisconnected(RedisChannelHandler<?, ?> connection) {
                    boolean wasConnected = subConnected.getAndSet(false);
                    if (wasConnected && !shuttingDown.get()) {
                        log.warn("Redis pub/sub disconnected; continuing locally until reconnect");
                        notifyDisconnected();
                    }
                }

                @Override
                public void onRedisExceptionCaught(RedisChannelHandler<?, ?> connection, Throwable cause) {
                    logWarnRateLimited(lastConnectWarnMs, "Redis pub/sub connection error: {}", cause.getMessage());
                }
            });

            sub.sync().subscribe(matchChannel, chatChannel);

            this.redisClient = client;
            this.pubConnection = pub;
            this.subConnection = sub;
            this.pubConnected.set(true);
            this.subConnected.set(true);
            this.initialized.set(true);

            log.info("Redis WebSocket relay connected (instanceId={}, matchChannel={}, chatChannel={})",
                    instanceId, matchChannel, chatChannel);

            broadcastLocalPresence();
            lastHeartbeatSentMs = System.currentTimeMillis();
            notifyReconnected();
        } catch (Exception ex) {
            logWarnRateLimited(lastConnectWarnMs,
                    "Redis relay unavailable at startup/retry ({}); continuing in local mode and retrying",
                    ex.getMessage());
            closeQuietly(sub);
            closeQuietly(pub);
            shutdownClientQuietly(client);
        } finally {
            connecting.set(false);
        }
    }

    private void handleSubReconnected(StatefulRedisPubSubConnection<String, String> sub, SocketAddress address) {
        if (shuttingDown.get()) {
            return;
        }
        try {
            sub.sync().subscribe(matchChannel, chatChannel);
            subConnected.set(true);
            log.info("Redis pub/sub reconnected ({}); re-subscribed to channels and triggering catch-up", address);
            broadcastLocalPresence();
            lastHeartbeatSentMs = System.currentTimeMillis();
            notifyReconnected();
        } catch (Exception ex) {
            subConnected.set(false);
            logWarnRateLimited(lastConnectWarnMs,
                    "Failed to re-subscribe Redis channels after reconnect: {}", ex.getMessage());
        }
    }

    private void onRawMessage(String channel, String rawJson) {
        if (shuttingDown.get()) {
            return;
        }
        if (matchChannel.equals(channel)) {
            matchDispatchExecutor.execute(() -> dispatchMatchMessage(rawJson));
        } else if (chatChannel.equals(channel)) {
            chatDispatchExecutor.execute(() -> dispatchChatMessage(rawJson));
        }
    }

    private void dispatchMatchMessage(String rawJson) {
        try {
            RedisEventEnvelope envelope = objectMapper.readValue(rawJson, RedisEventEnvelope.class);
            if (envelope == null || instanceId.equals(envelope.sourceInstanceId())) {
                return;
            }
            switch (envelope.type()) {
                case RedisEventEnvelope.TYPE_BALL -> {
                    if (envelope.matchId() != null && envelope.ball() != null) {
                        for (MatchEventListener listener : matchListeners) {
                            listener.onRemoteBall(envelope.matchId(), envelope.ball());
                        }
                    }
                }
                case RedisEventEnvelope.TYPE_COMMENTARY -> {
                    if (envelope.matchId() != null && envelope.ballSeq() != null && envelope.commentary() != null) {
                        for (MatchEventListener listener : matchListeners) {
                            listener.onRemoteCommentary(envelope.matchId(), envelope.ballSeq(), envelope.commentary());
                        }
                    }
                }
                case RedisEventEnvelope.TYPE_INNINGS_SUMMARY -> {
                    if (envelope.matchId() != null && envelope.summary() != null) {
                        for (SummaryReconnectListener summaryListener : summaryListeners) {
                            summaryListener.onRemoteInningsSummarySeen(envelope.matchId(), envelope.summary());
                        }
                        for (MatchEventListener listener : matchListeners) {
                            listener.onRemoteInningsSummary(envelope.matchId(), envelope.summary());
                        }
                    }
                }
                case RedisEventEnvelope.TYPE_PRESENCE -> {
                    if (envelope.matchId() != null && envelope.sourceInstanceId() != null) {
                        updateRemotePresence(
                                envelope.matchId(),
                                envelope.sourceInstanceId(),
                                envelope.viewerCount() == null ? 0 : envelope.viewerCount()
                        );
                    }
                }
                default -> log.debug("Ignoring unknown Redis match event type '{}'", envelope.type());
            }
        } catch (Exception ex) {
            log.warn("Failed to process Redis match event: {}", ex.getMessage());
        }
    }

    private void dispatchChatMessage(String rawJson) {
        try {
            RedisEventEnvelope envelope = objectMapper.readValue(rawJson, RedisEventEnvelope.class);
            if (envelope == null || instanceId.equals(envelope.sourceInstanceId())) {
                return;
            }
            if (RedisEventEnvelope.TYPE_CHAT.equals(envelope.type()) && envelope.chat() != null) {
                for (ChatEventListener listener : chatListeners) {
                    listener.onRemoteChatMessage(envelope.chat());
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to process Redis chat event: {}", ex.getMessage());
        }
    }

    private void updateRemotePresence(String matchId, String remoteInstanceId, int viewerCount) {
        if (viewerCount <= 0) {
            ConcurrentHashMap<String, Long> instances = remoteViewerExpiries.get(matchId);
            if (instances != null) {
                instances.remove(remoteInstanceId);
            }
            return;
        }
        long expiresAt = System.currentTimeMillis() + presenceTtlMs;
        remoteViewerExpiries
                .computeIfAbsent(matchId, ignored -> new ConcurrentHashMap<>())
                .put(remoteInstanceId, expiresAt);
    }

    private void pruneExpiredPresence() {
        long now = System.currentTimeMillis();
        for (ConcurrentHashMap<String, Long> instances : remoteViewerExpiries.values()) {
            instances.entrySet().removeIf(entry -> entry.getValue() <= now);
        }
    }

    private void broadcastLocalPresence() {
        Map<String, Integer> activeMatches = localPresenceSupplier.get();
        if (activeMatches == null || activeMatches.isEmpty()) {
            return;
        }
        for (Map.Entry<String, Integer> entry : activeMatches.entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                publishPresence(entry.getKey(), entry.getValue());
            }
        }
    }

    private void notifyDisconnected() {
        lifecycleExecutor.execute(() -> {
            for (MatchEventListener listener : matchListeners) {
                try {
                    listener.onRelayDisconnected();
                } catch (Exception ex) {
                    log.debug("Match listener disconnect hook failed: {}", ex.getMessage());
                }
            }
            for (ChatEventListener listener : chatListeners) {
                try {
                    listener.onRelayDisconnected();
                } catch (Exception ex) {
                    log.debug("Chat listener disconnect hook failed: {}", ex.getMessage());
                }
            }
        });
    }

    private void notifyReconnected() {
        lifecycleExecutor.execute(() -> {
            for (MatchEventListener listener : matchListeners) {
                try {
                    listener.onRelayReconnected();
                } catch (Exception ex) {
                    log.warn("Match listener reconnect catch-up failed: {}", ex.getMessage());
                }
            }
            for (ChatEventListener listener : chatListeners) {
                try {
                    listener.onRelayReconnected();
                } catch (Exception ex) {
                    log.warn("Chat listener reconnect catch-up failed: {}", ex.getMessage());
                }
            }
            for (SummaryReconnectListener listener : summaryListeners) {
                try {
                    listener.onRelayReconnected();
                } catch (Exception ex) {
                    log.warn("Summary listener reconnect catch-up failed: {}", ex.getMessage());
                }
            }
        });
    }

    private void publish(String channel, RedisEventEnvelope envelope) {
        if (shuttingDown.get() || !pubConnected.get()) {
            return;
        }
        StatefulRedisConnection<String, String> conn = this.pubConnection;
        if (conn == null || !conn.isOpen()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(envelope);
            conn.async().publish(channel, json).whenComplete((receivers, ex) -> {
                if (ex != null && !shuttingDown.get()) {
                    logWarnRateLimited(lastPublishWarnMs,
                            "Redis publish failed on channel '{}' (type={}): {}",
                            channel, envelope.type(), ex.getMessage());
                }
            });
        } catch (Exception ex) {
            logWarnRateLimited(lastPublishWarnMs,
                    "Redis publish error on channel '{}' (type={}): {}",
                    channel, envelope.type(), ex.getMessage());
        }
    }

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public boolean isConnected() {
        return pubConnected.get() && subConnected.get();
    }

    @Override
    public String instanceId() {
        return instanceId;
    }

    @Override
    public void publishBall(String matchId, BallResponse ball) {
        publish(matchChannel, RedisEventEnvelope.ball(instanceId, matchId, ball));
    }

    @Override
    public void publishCommentary(String matchId, int ballSeq, String commentary) {
        publish(matchChannel, RedisEventEnvelope.commentary(instanceId, matchId, ballSeq, commentary));
    }

    @Override
    public void publishInningsSummary(String matchId, InningsSummaryDto summary) {
        publish(matchChannel, RedisEventEnvelope.inningsSummary(instanceId, matchId, summary));
    }

    @Override
    public void publishChatMessage(ChatMessageResponse message) {
        publish(chatChannel, RedisEventEnvelope.chat(instanceId, message));
    }

    @Override
    public void publishPresence(String matchId, int viewerCount) {
        publish(matchChannel, RedisEventEnvelope.presence(instanceId, matchId, viewerCount));
    }

    @Override
    public boolean hasRemoteViewers(String matchId) {
        ConcurrentHashMap<String, Long> instances = remoteViewerExpiries.get(matchId);
        if (instances == null || instances.isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (Long expiresAt : instances.values()) {
            if (expiresAt != null && expiresAt > now) {
                return true;
            }
        }
        return false;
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
        this.localPresenceSupplier = supplier == null ? Map::of : supplier;
    }

    private void logWarnRateLimited(AtomicLong lastMs, String format, Object... args) {
        long now = System.currentTimeMillis();
        long prev = lastMs.get();
        if (now - prev >= WARN_LOG_INTERVAL_MS && lastMs.compareAndSet(prev, now)) {
            log.warn(format, args);
        } else {
            log.debug(format, args);
        }
    }

    @PreDestroy
    public void shutdown() {
        if (!shuttingDown.compareAndSet(false, true)) {
            return;
        }
        try {
            if (pubConnected.get() && pubConnection != null && pubConnection.isOpen()) {
                Map<String, Integer> activeMatches = localPresenceSupplier.get();
                if (activeMatches != null) {
                    for (String matchId : activeMatches.keySet()) {
                        String json = objectMapper.writeValueAsString(
                                RedisEventEnvelope.presence(instanceId, matchId, 0)
                        );
                        pubConnection.async().publish(matchChannel, json);
                    }
                }
            }
        } catch (Exception ignored) {
            // Best effort shutdown presence clear
        }
        maintenanceExecutor.shutdownNow();
        matchDispatchExecutor.shutdownNow();
        chatDispatchExecutor.shutdownNow();
        lifecycleExecutor.shutdownNow();
        closeQuietly(subConnection);
        closeQuietly(pubConnection);
        shutdownClientQuietly(redisClient);
    }

    private static void closeQuietly(StatefulRedisConnection<?, ?> connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception ignored) {
        }
    }

    private static void closeQuietly(StatefulRedisPubSubConnection<?, ?> connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception ignored) {
        }
    }

    private static void shutdownClientQuietly(RedisClient client) {
        if (client == null) {
            return;
        }
        try {
            client.shutdown(Duration.ofMillis(100), Duration.ofMillis(500));
        } catch (Exception ignored) {
        }
    }
}
