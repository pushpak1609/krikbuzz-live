package com.krikbuzz.live.redis;

import com.krikbuzz.live.ai.AiDtos.InningsSummaryDto;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.match.MatchDtos.BallResponse;

/**
 * Envelope published across Redis pub/sub channels so instances can ignore their own echoes
 * and route typed match/chat events cleanly.
 */
public record RedisEventEnvelope(
        String sourceInstanceId,
        String type,
        String matchId,
        BallResponse ball,
        Integer ballSeq,
        String commentary,
        InningsSummaryDto summary,
        ChatMessageResponse chat,
        Integer viewerCount
) {
    public static final String TYPE_BALL = "ball";
    public static final String TYPE_COMMENTARY = "commentary";
    public static final String TYPE_INNINGS_SUMMARY = "innings_summary";
    public static final String TYPE_CHAT = "chat";
    public static final String TYPE_PRESENCE = "presence";

    public static RedisEventEnvelope ball(String sourceInstanceId, String matchId, BallResponse ball) {
        return new RedisEventEnvelope(sourceInstanceId, TYPE_BALL, matchId, ball, null, null, null, null, null);
    }

    public static RedisEventEnvelope commentary(
            String sourceInstanceId,
            String matchId,
            int ballSeq,
            String commentary
    ) {
        return new RedisEventEnvelope(sourceInstanceId, TYPE_COMMENTARY, matchId, null, ballSeq, commentary, null, null, null);
    }

    public static RedisEventEnvelope inningsSummary(
            String sourceInstanceId,
            String matchId,
            InningsSummaryDto summary
    ) {
        return new RedisEventEnvelope(sourceInstanceId, TYPE_INNINGS_SUMMARY, matchId, null, null, null, summary, null, null);
    }

    public static RedisEventEnvelope chat(String sourceInstanceId, ChatMessageResponse chat) {
        return new RedisEventEnvelope(sourceInstanceId, TYPE_CHAT, chat.matchId(), null, null, null, null, chat, null);
    }

    public static RedisEventEnvelope presence(String sourceInstanceId, String matchId, int viewerCount) {
        return new RedisEventEnvelope(sourceInstanceId, TYPE_PRESENCE, matchId, null, null, null, null, null, viewerCount);
    }
}
