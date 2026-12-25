package com.krikbuzz.live.chat;

import com.krikbuzz.live.chat.ChatDtos.ChatHistoryResponse;
import com.krikbuzz.live.chat.ChatDtos.ChatMessageResponse;
import com.krikbuzz.live.chat.ChatDtos.PostChatMessageRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches/{id}/chat")
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @GetMapping
    public ChatHistoryResponse getRecentChat(
            @PathVariable String id,
            @RequestParam(name = "limit", required = false) Integer limit
    ) {
        return chatService.getRecentMessages(id, limit);
    }

    @PostMapping
    public ResponseEntity<ChatMessageResponse> postChatMessage(
            @PathVariable String id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody PostChatMessageRequest request
    ) {
        Long userId = extractUserId(jwt);
        ChatMessageResponse created = chatService.postMessage(id, userId, request.text());
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    private static Long extractUserId(Jwt jwt) {
        if (jwt == null || jwt.getSubject() == null) {
            throw new IllegalArgumentException("Invalid authentication token");
        }
        try {
            return Long.parseLong(jwt.getSubject());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid authentication token subject");
        }
    }
}
