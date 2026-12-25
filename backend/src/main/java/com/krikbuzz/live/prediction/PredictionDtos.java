package com.krikbuzz.live.prediction;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;

public final class PredictionDtos {

    private PredictionDtos() {
    }

    public record CreatePredictionRequest(
            @NotNull(message = "innings is required")
            @Min(value = 1, message = "innings must be 1 or 2")
            @Max(value = 2, message = "innings must be 1 or 2")
            Integer innings,

            @NotNull(message = "over is required")
            @Min(value = 0, message = "over must be >= 0")
            Integer over,

            @NotBlank(message = "bucket is required")
            String bucket
    ) {
    }

    public record PredictionResponse(
            Long id,
            String matchId,
            int cycle,
            int innings,
            int over,
            String bucket,
            Integer points,
            Integer actualRuns,
            String actualBucket,
            String status,
            Instant createdAt,
            Instant scoredAt
    ) {
        public static PredictionResponse from(Prediction p) {
            String status = p.getPoints() != null ? "SCORED" : "PENDING";
            return new PredictionResponse(
                    p.getId(),
                    p.getMatchId(),
                    p.getCycle(),
                    p.getInnings(),
                    p.getOverNo(),
                    p.getBucket(),
                    p.getPoints(),
                    p.getActualRuns(),
                    p.getActualBucket(),
                    status,
                    p.getCreatedAt(),
                    p.getScoredAt()
            );
        }
    }

    public record MyPredictionsResponse(
            String matchId,
            int currentCycle,
            List<PredictionResponse> predictions
    ) {
    }

    public record LeaderboardEntryResponse(
            int rank,
            Long userId,
            String name,
            long points,
            long predictionsScored,
            long exactHits,
            long neighbourHits
    ) {
    }

    public record LeaderboardResponse(
            String matchId,
            int currentCycle,
            Integer cycleFilter,
            long totalScoredPredictions,
            List<LeaderboardEntryResponse> entries
    ) {
    }
}
