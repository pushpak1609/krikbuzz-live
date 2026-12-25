package com.krikbuzz.live.prediction;

import com.krikbuzz.live.match.BallRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Scores predictions for a completed over (or an over ended mid-over by innings end).
 * Runs asynchronously off the ball-broadcast path so WebSocket fan-out is never slowed.
 */
@Service
public class OverScoringService {

    private static final Logger log = LoggerFactory.getLogger(OverScoringService.class);

    private final PredictionRepository predictionRepository;
    private final BallRepository ballRepository;
    private final TransactionTemplate transactionTemplate;
    private final ExecutorService scoringExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public OverScoringService(
            PredictionRepository predictionRepository,
            BallRepository ballRepository,
            TransactionTemplate transactionTemplate
    ) {
        this.predictionRepository = predictionRepository;
        this.ballRepository = ballRepository;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Submits scoring work to a virtual thread so the caller (after-commit ball broadcast)
     * returns immediately without executing any prediction queries or updates.
     */
    public CompletableFuture<Integer> scoreCompletedOverAsync(
            String matchId,
            int cycle,
            int innings,
            int overNo
    ) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return scoreCompletedOver(matchId, cycle, innings, overNo);
            } catch (Exception ex) {
                log.error("Failed to score predictions for match='{}' cycle={} innings={} over={}",
                        matchId, cycle, innings, overNo, ex);
                return 0;
            }
        }, scoringExecutor);
    }

    /**
     * Idempotently scores all unscored predictions for the given over.
     * Uses WHERE points IS NULL so repeated calls never double-score.
     */
    public int scoreCompletedOver(String matchId, int cycle, int innings, int overNo) {
        Integer updated = transactionTemplate.execute(status -> {
            boolean hasUnscored = predictionRepository
                    .existsByMatchIdAndCycleAndInningsAndOverNoAndPointsIsNull(matchId, cycle, innings, overNo);
            if (!hasUnscored) {
                return 0;
            }

            int actualRuns = ballRepository.sumRunsForOver(matchId, cycle, innings, overNo);
            PredictionBucket actualBucket = PredictionBucket.forRuns(actualRuns);
            Instant now = Instant.now();

            int total = 0;
            for (PredictionBucket candidate : PredictionBucket.values()) {
                int pts = candidate.scoreAgainst(actualBucket);
                total += predictionRepository.scoreBucket(
                        matchId,
                        cycle,
                        innings,
                        overNo,
                        candidate.label(),
                        pts,
                        actualRuns,
                        actualBucket.label(),
                        now
                );
            }
            if (total > 0) {
                log.debug("Scored {} prediction(s) for match='{}' cycle={} innings={} over={} (actual={} runs, bucket={})",
                        total, matchId, cycle, innings, overNo, actualRuns, actualBucket.label());
            }
            return total;
        });
        return updated == null ? 0 : updated;
    }

    @PreDestroy
    public void shutdown() {
        scoringExecutor.shutdown();
        try {
            if (!scoringExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                scoringExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            scoringExecutor.shutdownNow();
        }
    }
}
