package com.krikbuzz.live.ai;

import com.krikbuzz.live.ai.AiDtos.AskQuestionRequest;
import com.krikbuzz.live.ai.AiDtos.AskQuestionResponse;
import com.krikbuzz.live.ai.AiDtos.InningsSummariesResponse;
import jakarta.validation.Valid;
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
@RequestMapping("/api/matches/{id}")
public class AiController {

    private final MatchAskService matchAskService;
    private final InningsSummaryService inningsSummaryService;

    public AiController(MatchAskService matchAskService, InningsSummaryService inningsSummaryService) {
        this.matchAskService = matchAskService;
        this.inningsSummaryService = inningsSummaryService;
    }

    @PostMapping("/ask")
    public AskQuestionResponse ask(
            @PathVariable String id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody AskQuestionRequest request
    ) {
        Long userId = extractUserId(jwt);
        String answer = matchAskService.ask(id, userId, request.question());
        return new AskQuestionResponse(answer);
    }

    @GetMapping("/summaries")
    public InningsSummariesResponse getSummaries(
            @PathVariable String id,
            @RequestParam(name = "cycle", required = false) Integer cycle
    ) {
        if (cycle != null && cycle < 1) {
            throw new IllegalArgumentException("cycle must be >= 1");
        }
        return inningsSummaryService.getSummaries(id, cycle);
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
