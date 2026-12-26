package com.krikbuzz.live.redis;

import com.krikbuzz.live.ai.AiDtos.InningsSummaryDto;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.match.MatchDtos.BallResponse;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Abstraction for relaying WebSocket events across backend instances.
 * Without REDIS_URL configured, {@link NoOpWsEventRelay} is active and single-instance
 * behavior is completely unchanged.
 */
public interface WsEventRelay {

    boolean isEnabled();

    boolean isConnected();

    String instanceId();

    void publishBall(String matchId, BallResponse ball);

    void publishCommentary(String matchId, int ballSeq, String commentary);

    void publishInningsSummary(String matchId, InningsSummaryDto summary);

    void publishChatMessage(ChatMessageResponse message);

    void publishPresence(String matchId, int viewerCount);

    boolean hasRemoteViewers(String matchId);

    void registerMatchListener(MatchEventListener listener);

    void registerChatListener(ChatEventListener listener);

    void registerSummaryListener(SummaryReconnectListener listener);

    void setLocalPresenceSupplier(Supplier<Map<String, Integer>> supplier);

    interface MatchEventListener {
        void onRemoteBall(String matchId, BallResponse ball);

        void onRemoteCommentary(String matchId, int ballSeq, String commentary);

        void onRemoteInningsSummary(String matchId, InningsSummaryDto summary);

        default void onRelayDisconnected() {
        }

        default void onRelayReconnected() {
        }
    }

    interface ChatEventListener {
        void onRemoteChatMessage(ChatMessageResponse message);

        default void onRelayDisconnected() {
        }

        default void onRelayReconnected() {
        }
    }

    interface SummaryReconnectListener {
        default void onRemoteInningsSummarySeen(String matchId, InningsSummaryDto summary) {
        }

        default void onRelayReconnected() {
        }
    }
}
