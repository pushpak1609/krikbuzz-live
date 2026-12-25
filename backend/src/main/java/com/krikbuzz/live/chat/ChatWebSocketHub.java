package com.krikbuzz.live.chat;

import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.chat.ChatDtos.ChatWsMessage;
import com.krikbuzz.live.ws.AppWebSocketProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Separate in-memory WebSocket broadcast hub for /ws/chat.
 * Completely isolated from the ball delivery WebSocket hub (/ws).
 */
@Component
public class ChatWebSocketHub {

    private static final Logger log = LoggerFactory.getLogger(ChatWebSocketHub.class);
    private static final int DRAIN_BATCH_SIZE = 16;

    private final ObjectMapper objectMapper;
    private final AppWebSocketProperties properties;

    private final ConcurrentHashMap<String, Set<ChatClient>> matchSubscribers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ChatClient> clientsById = new ConcurrentHashMap<>();
    private final ExecutorService sendExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public ChatWebSocketHub(ObjectMapper objectMapper, AppWebSocketProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public void register(WebSocketSession rawSession, String matchId) {
        WebSocketSession guarded = wrapSession(rawSession);
        ChatClient client = new ChatClient(
                rawSession.getId(),
                rawSession,
                guarded,
                matchId,
                properties.maxQueueMessages(),
                properties.maxQueueBytes()
        );
        clientsById.put(client.id, client);
        matchSubscribers.computeIfAbsent(matchId, ignored -> ConcurrentHashMap.newKeySet()).add(client);
    }

    public void publishChatMessage(ChatMessageResponse message) {
        Set<ChatClient> subscribers = matchSubscribers.get(message.matchId());
        if (subscribers == null || subscribers.isEmpty()) {
            return;
        }

        String json = objectMapper.writeValueAsString(ChatWsMessage.from(message));
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        QueuedFrame frame = new QueuedFrame(new TextMessage(json), bytes);

        List<ChatClient> overflowed = null;
        for (ChatClient client : subscribers) {
            if (!client.enqueue(frame)) {
                if (overflowed == null) {
                    overflowed = new ArrayList<>();
                }
                overflowed.add(client);
                continue;
            }
            scheduleDrain(client);
        }

        if (overflowed != null) {
            for (ChatClient client : overflowed) {
                evictAndClose(client, CloseStatus.POLICY_VIOLATION, "Chat consumer queue limit exceeded");
            }
        }
    }

    public void removeSession(String sessionId, CloseStatus status) {
        ChatClient client = clientsById.remove(sessionId);
        if (client == null) {
            return;
        }
        detach(client);
        client.markClosed();
        log.debug("Cleaned up chat WebSocket session {} for match '{}' (status={})",
                sessionId, client.matchId, status);
    }

    public int getActiveSessionCount(String matchId) {
        Set<ChatClient> subscribers = matchSubscribers.get(matchId);
        return subscribers == null ? 0 : subscribers.size();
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
        List<ChatClient> snapshot = new ArrayList<>(clientsById.values());
        for (ChatClient client : snapshot) {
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

    private void detach(ChatClient client) {
        Set<ChatClient> subscribers = matchSubscribers.get(client.matchId);
        if (subscribers != null) {
            subscribers.remove(client);
        }
    }

    private void evictAndClose(ChatClient client, CloseStatus status, String reason) {
        ChatClient removed = clientsById.remove(client.id);
        detach(client);
        boolean newlyClosed = client.markClosed();
        if (removed != null || newlyClosed) {
            log.debug("Evicting chat WebSocket session {} for match '{}': {}", client.id, client.matchId, reason);
            closeQuietly(client.rawSession, status);
        }
    }

    private void scheduleDrain(ChatClient client) {
        if (client.isClosed() || !client.draining.compareAndSet(false, true)) {
            return;
        }
        try {
            sendExecutor.execute(() -> drainLoop(client));
        } catch (Exception ex) {
            client.draining.set(false);
            evictAndClose(client, CloseStatus.SERVER_ERROR, "Send executor unavailable");
        }
    }

    private void drainLoop(ChatClient client) {
        try {
            int sent = 0;
            while (sent < DRAIN_BATCH_SIZE) {
                if (client.isClosed() || !client.session.isOpen()) {
                    evictAndClose(client, CloseStatus.GOING_AWAY, "Session closed");
                    return;
                }
                QueuedFrame next = client.poll();
                if (next == null) {
                    break;
                }
                client.session.sendMessage(next.frame());
                sent++;
            }
        } catch (Exception ex) {
            evictAndClose(client, CloseStatus.SESSION_NOT_RELIABLE, "Send failed: " + ex.getMessage());
            return;
        } finally {
            client.draining.set(false);
        }

        if (!client.isClosed() && client.hasQueued()) {
            scheduleDrain(client);
        }
    }

    private record QueuedFrame(TextMessage frame, int byteSize) {
    }

    private static final class ChatClient {
        final String id;
        final WebSocketSession rawSession;
        final WebSocketSession session;
        final String matchId;
        final AtomicBoolean draining = new AtomicBoolean(false);

        private final int maxQueueMessages;
        private final int maxQueueBytes;
        private final Object lock = new Object();
        private volatile boolean closed = false;
        private final Deque<QueuedFrame> queue = new ArrayDeque<>();
        private int queuedBytes = 0;

        ChatClient(
                String id,
                WebSocketSession rawSession,
                WebSocketSession session,
                String matchId,
                int maxQueueMessages,
                int maxQueueBytes
        ) {
            this.id = id;
            this.rawSession = rawSession;
            this.session = session;
            this.matchId = matchId;
            this.maxQueueMessages = maxQueueMessages;
            this.maxQueueBytes = maxQueueBytes;
        }

        boolean enqueue(QueuedFrame frame) {
            synchronized (lock) {
                if (closed) {
                    return true;
                }
                if (queue.size() >= maxQueueMessages || (queuedBytes + frame.byteSize()) > maxQueueBytes) {
                    return false;
                }
                queue.addLast(frame);
                queuedBytes += frame.byteSize();
                return true;
            }
        }

        QueuedFrame poll() {
            synchronized (lock) {
                QueuedFrame next = queue.pollFirst();
                if (next != null) {
                    queuedBytes -= next.byteSize();
                }
                return next;
            }
        }

        boolean hasQueued() {
            synchronized (lock) {
                return !queue.isEmpty();
            }
        }

        boolean isClosed() {
            return closed;
        }

        boolean markClosed() {
            synchronized (lock) {
                if (closed) {
                    return false;
                }
                closed = true;
                queue.clear();
                queuedBytes = 0;
                return true;
            }
        }
    }
}
