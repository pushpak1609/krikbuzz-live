package com.krikbuzz.live.chat;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

public final class ChatDtos {

    private ChatDtos() {
    }

    public record PostChatMessageRequest(
            @NotBlank(message = "Message cannot be empty")
            @Size(max = 500, message = "Message must be 500 characters or fewer")
            String text
    ) {
    }

    public record ChatMessageResponse(
            Long id,
            String matchId,
            Long userId,
            String senderName,
            String text,
            Instant createdAt
    ) {
        public static ChatMessageResponse from(ChatMessage entity) {
            return new ChatMessageResponse(
                    entity.getId(),
                    entity.getMatchId(),
                    entity.getUserId(),
                    entity.getSenderName(),
                    entity.getBody(),
                    entity.getCreatedAt()
            );
        }
    }

    public record ChatHistoryResponse(
            String matchId,
            List<ChatMessageResponse> messages
    ) {
    }

    public record ChatWsMessage(
            String type,
            Long id,
            String matchId,
            Long userId,
            String senderName,
            String text,
            Instant createdAt
    ) {
        public static ChatWsMessage from(ChatMessageResponse msg) {
            return new ChatWsMessage(
                    "chat",
                    msg.id(),
                    msg.matchId(),
                    msg.userId(),
                    msg.senderName(),
                    msg.text(),
                    msg.createdAt()
            );
        }
    }
}
