package com.krikbuzz.live.prediction;

import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.CricketMatchEngine;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchLockRegistry;
import com.krikbuzz.live.match.MatchNotFoundException;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.prediction.PredictionDtos.CreatePredictionRequest;
import com.krikbuzz.live.prediction.PredictionDtos.LeaderboardEntryResponse;
import com.krikbuzz.live.prediction.PredictionDtos.LeaderboardResponse;
import com.krikbuzz.live.prediction.PredictionDtos.MyPredictionsResponse;
import com.krikbuzz.live.prediction.PredictionDtos.PredictionResponse;
import com.krikbuzz.live.prediction.PredictionRepository.LeaderboardRow;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

@Service
public class PredictionService {

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;
    private final PredictionRepository predictionRepository;
    private final MatchLockRegistry matchLockRegistry;
    private final TransactionTemplate transactionTemplate;

    public PredictionService(
            MatchRepository matchRepository,
            BallRepository ballRepository,
            PredictionRepository predictionRepository,
            MatchLockRegistry matchLockRegistry,
            TransactionTemplate transactionTemplate
    ) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
        this.predictionRepository = predictionRepository;
        this.matchLockRegistry = matchLockRegistry;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Submits a prediction atomically with the ball simulator using the shared per-match lock
     * plus a pessimistic row lock on matches. Only unstarted overs in the current cycle are accepted.
     */
    public PredictionResponse createPrediction(String matchId, Long userId, CreatePredictionRequest request) {
        PredictionBucket bucket = PredictionBucket.fromLabel(request.bucket());
        int innings = request.innings();
        int over = request.over();

        return matchLockRegistry.withLock(matchId, () ->
                transactionTemplate.execute(status -> {
                    Match match = matchRepository.findByIdForUpdate(matchId)
                            .orElseThrow(() -> new MatchNotFoundException(matchId));

                    if (over < 0 || over >= match.getTotalOvers()) {
                        throw new IllegalArgumentException(
                                "over must be between 0 and " + (match.getTotalOvers() - 1)
                        );
                    }

                    int currentCycle = match.getCurrentCycle();
                    List<Ball> cycleBalls = ballRepository.findByMatchIdAndCycleOrderBySeqAsc(matchId, currentCycle);
                    CricketMatchEngine engine = CricketMatchEngine.replay(
                            match.getTeamOne(),
                            match.getTeamTwo(),
                            match.getTotalOvers(),
                            currentCycle,
                            cycleBalls
                    );

                    assertOverIsOpen(engine, cycleBalls, innings, over);

                    try {
                        Prediction prediction = new Prediction(userId, matchId, currentCycle, innings, over, bucket.label());
                        Prediction saved = predictionRepository.saveAndFlush(prediction);
                        return PredictionResponse.from(saved);
                    } catch (DataIntegrityViolationException ex) {
                        throw new PredictionAlreadyExistsException(
                                "You already submitted a prediction for innings " + innings
                                        + ", over " + (over + 1) + " in cycle " + currentCycle
                        );
                    }
                })
        );
    }

    @Transactional(readOnly = true)
    public MyPredictionsResponse getMyPredictions(String matchId, Long userId, boolean allCycles) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new MatchNotFoundException(matchId));

        List<Prediction> rows = allCycles
                ? predictionRepository.findByMatchIdAndUserIdOrderByCycleDescInningsDescOverNoDesc(matchId, userId)
                : predictionRepository.findByMatchIdAndCycleAndUserIdOrderByInningsDescOverNoDesc(
                        matchId, match.getCurrentCycle(), userId);

        List<PredictionResponse> predictions = rows.stream()
                .map(PredictionResponse::from)
                .toList();
        return new MyPredictionsResponse(matchId, match.getCurrentCycle(), predictions);
    }

    @Transactional(readOnly = true)
    public LeaderboardResponse getLeaderboard(String matchId, Integer cycleFilter) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new MatchNotFoundException(matchId));

        if (cycleFilter != null && cycleFilter < 1) {
            throw new IllegalArgumentException("cycle must be >= 1");
        }

        List<LeaderboardRow> rows = cycleFilter == null
                ? predictionRepository.findLeaderboardForMatch(matchId)
                : predictionRepository.findLeaderboardForMatchAndCycle(matchId, cycleFilter);

        List<LeaderboardEntryResponse> entries = new ArrayList<>(rows.size());
        long totalScoredPredictions = 0;
        int rank = 0;
        Long prevPoints = null;

        for (int i = 0; i < rows.size(); i++) {
            LeaderboardRow row = rows.get(i);
            if (prevPoints == null || row.getPoints() != prevPoints) {
                rank = i + 1;
                prevPoints = row.getPoints();
            }
            totalScoredPredictions += row.getPredictionsScored();
            entries.add(new LeaderboardEntryResponse(
                    rank,
                    row.getUserId(),
                    row.getName(),
                    row.getPoints(),
                    row.getPredictionsScored(),
                    row.getExactHits(),
                    row.getNeighbourHits()
            ));
        }

        return new LeaderboardResponse(matchId, match.getCurrentCycle(), cycleFilter, totalScoredPredictions, entries);
    }

    private static void assertOverIsOpen(
            CricketMatchEngine engine,
            List<Ball> cycleBalls,
            int requestedInnings,
            int requestedOver
    ) {
        if (engine.isCycleComplete()) {
            throw new OverLockedException(
                    "This match cycle has finished. Predictions reopen when the next cycle begins."
            );
        }

        int currentInnings = engine.getInnings();

        if (requestedInnings < currentInnings) {
            throw new OverLockedException("Innings " + requestedInnings + " has already finished.");
        }

        if (requestedInnings > currentInnings) {
            // Innings 2 has not started yet, so all its overs are open.
            return;
        }

        if (engine.isInningsFinished()) {
            throw new OverLockedException("Innings " + currentInnings + " has already finished.");
        }

        if (requestedOver < engine.getOverNo()) {
            throw new OverLockedException(
                    "Over " + (requestedOver + 1) + " of innings " + requestedInnings + " has already finished."
            );
        }

        // Check whether ANY ball (including wides/no-balls) has already been bowled in this over.
        boolean overStarted = cycleBalls.stream()
                .anyMatch(b -> b.getInnings() == requestedInnings && b.getOverNo() == requestedOver);
        if (overStarted) {
            throw new OverLockedException(
                    "Over " + (requestedOver + 1) + " of innings " + requestedInnings + " has already started and is locked."
            );
        }
    }
}
