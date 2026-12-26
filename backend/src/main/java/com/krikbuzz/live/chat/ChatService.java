package com.krikbuzz.live.chat;

import com.krikbuzz.live.chat.ChatDtos.ChatHistoryResponse;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.chat.ChatModerationService.ModerationOutcome;
import com.krikbuzz.live.chat.ChatRateLimiter.RateLimitResult;
import com.krikbuzz.live.match.MatchNotFoundException;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.user.User;
import com.krikbuzz.live.user.UserRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class ChatService {

    private final ChatMessageRepository chatMessageRepository;
    private final MatchRepository matchRepository;
    private final UserRepository userRepository;
    private final ChatRateLimiter rateLimiter;
    private final ChatModerationService moderationService;
    private final ChatWebSocketHub chatWebSocketHub;
    private final TransactionTemplate transactionTemplate;
    private final AppChatProperties properties;

    public ChatService(
            ChatMessageRepository chatMessageRepository,
            MatchRepository matchRepository,
            UserRepository userRepository,
            ChatRateLimiter rateLimiter,
            ChatModerationService moderationService,
            ChatWebSocketHub chatWebSocketHub,
            TransactionTemplate transactionTemplate,
            AppChatProperties properties
    ) {
        this.chatMessageRepository = chatMessageRepository;
        this.matchRepository = matchRepository;
        this.userRepository = userRepository;
        this.rateLimiter = rateLimiter;
        this.moderationService = moderationService;
        this.chatWebSocketHub = chatWebSocketHub;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;

        this.chatWebSocketHub.setCatchUpProvider(new ChatWebSocketHub.ChatCatchUpProvider() {
            @Override
            public long findMaxMessageId(String matchId) {
                return chatMessageRepository.findMaxIdByMatchId(matchId);
            }

            @Override
            public List<ChatMessageResponse> findMessagesAfter(String matchId, long afterId) {
                return chatMessageRepository.findByMatchIdAndIdGreaterThanOrderByIdAsc(matchId, afterId)
                        .stream()
                        .map(ChatMessageResponse::from)
                        .toList();
            }
        });
    }

    @Transactional(readOnly = true)
    public ChatHistoryResponse getRecentMessages(String matchId, Integer requestedLimit) {
        if (!matchRepository.existsById(matchId)) {
            throw new MatchNotFoundException(matchId);
        }

        int limit = requestedLimit == null ? properties.defaultHistoryLimit() : requestedLimit;
        if (limit < 1 || limit > properties.maxHistoryLimit()) {
            throw new IllegalArgumentException(
                    "limit must be between 1 and " + properties.maxHistoryLimit()
            );
        }

        List<ChatMessage> newestFirst = chatMessageRepository
                .findByMatchIdOrderByCreatedAtDescIdDesc(matchId, PageRequest.of(0, limit));
        List<ChatMessage> chronological = new ArrayList<>(newestFirst);
        Collections.reverse(chronological);

        List<ChatMessageResponse> responses = chronological.stream()
                .map(ChatMessageResponse::from)
                .toList();
        return new ChatHistoryResponse(matchId, responses);
    }

    public ChatMessageResponse postMessage(String matchId, Long userId, String rawText) {
        if (!matchRepository.existsById(matchId)) {
            throw new MatchNotFoundException(matchId);
        }

        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Message cannot be empty");
        }
        if (text.length() > properties.maxMessageLength()) {
            throw new IllegalArgumentException(
                    "Message must be " + properties.maxMessageLength() + " characters or fewer"
            );
        }

        // Enforce rate limit BEFORE calling Gemini moderation to protect API quota.
        RateLimitResult rateLimit = rateLimiter.tryAcquire(userId);
        if (!rateLimit.isAllowed()) {
            throw new ChatRateLimitException(
                    rateLimit.retryAfterSeconds(),
                    "Too many messages. Please wait " + rateLimit.retryAfterSeconds() + "s before sending again."
            );
        }

        // Moderate outside any DB transaction so network latency never holds a JDBC connection.
        ModerationOutcome moderation = moderationService.moderate(text);
        if (!moderation.allowed()) {
            throw new ChatModerationRejectedException(
                    "Message blocked by moderation. Please keep the chat respectful."
            );
        }

        return transactionTemplate.execute(status -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new IllegalArgumentException("User account not found"));

            ChatMessage saved = chatMessageRepository.save(
                    new ChatMessage(matchId, user.getId(), user.getName(), text)
            );
            ChatMessageResponse response = ChatMessageResponse.from(saved);

            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        chatWebSocketHub.publishChatMessage(response);
                    }
                });
            } else {
                chatWebSocketHub.publishChatMessage(response);
            }

            return response;
        });
    }
}
