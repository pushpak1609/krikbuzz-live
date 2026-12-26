package com.krikbuzz.live.redis;

import com.krikbuzz.live.ai.AiDtos.InningsSummaryDto;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.match.MatchDtos.BallResponse;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Default single-instance relay used when REDIS_URL is not configured.
 */
public final class NoOpWsEventRelay implements WsEventRelay {

    public static final NoOpWsEventRelay INSTANCE = new NoOpWsEventRelay();

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    public boolean isConnected() {
        return false;
    }

    @Override
    public String instanceId() {
        return "local";
    }

    @Override
    public void publishBall(String matchId, BallResponse ball) {
    }

    @Override
    public void publishCommentary(String matchId, int ballSeq, String commentary) {
    }

    @Override
    public void publishInningsSummary(String matchId, InningsSummaryDto summary) {
    }

    @Override
    public void publishChatMessage(ChatMessageResponse message) {
    }

    @Override
    public void publishPresence(String matchId, int viewerCount) {
    }

    @Override
    public boolean hasRemoteViewers(String matchId) {
        return false;
    }

    @Override
    public void registerMatchListener(MatchEventListener listener) {
    }

    @Override
    public void registerChatListener(ChatEventListener listener) {
    }

    @Override
    public void registerSummaryListener(SummaryReconnectListener listener) {
    }

    @Override
    public void setLocalPresenceSupplier(Supplier<Map<String, Integer>> supplier) {
    }
}
