package com.krikbuzz.live.prediction;

import com.krikbuzz.live.prediction.PredictionDtos.CreatePredictionRequest;
import com.krikbuzz.live.prediction.PredictionDtos.LeaderboardResponse;
import com.krikbuzz.live.prediction.PredictionDtos.MyPredictionsResponse;
import com.krikbuzz.live.prediction.PredictionDtos.PredictionResponse;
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
@RequestMapping("/api/matches/{id}")
public class PredictionController {

    private final PredictionService predictionService;

    public PredictionController(PredictionService predictionService) {
        this.predictionService = predictionService;
    }

    @PostMapping("/predictions")
    public ResponseEntity<PredictionResponse> createPrediction(
            @PathVariable String id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreatePredictionRequest request
    ) {
        Long userId = extractUserId(jwt);
        PredictionResponse created = predictionService.createPrediction(id, userId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/predictions")
    public MyPredictionsResponse getMyPredictions(
            @PathVariable String id,
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "allCycles", defaultValue = "false") boolean allCycles
    ) {
        Long userId = extractUserId(jwt);
        return predictionService.getMyPredictions(id, userId, allCycles);
    }

    @GetMapping("/leaderboard")
    public LeaderboardResponse getLeaderboard(
            @PathVariable String id,
            @RequestParam(name = "cycle", required = false) Integer cycle
    ) {
        return predictionService.getLeaderboard(id, cycle);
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
