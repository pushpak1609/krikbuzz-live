package com.krikbuzz.live.match;

import com.krikbuzz.live.ai.CommentaryUpgradeService;
import com.krikbuzz.live.ai.InningsSummaryService;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.prediction.OverScoringService;
import com.krikbuzz.live.push.PushNotificationService;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Service
public class BallSimulatorService {

    private static final Logger log = LoggerFactory.getLogger(BallSimulatorService.class);

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;
    private final AppSimulatorProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final BallWebSocketHub webSocketHub;
    private final MatchLockRegistry matchLockRegistry;
    private final OverScoringService overScoringService;
    private final CommentaryUpgradeService commentaryUpgradeService;
    private final InningsSummaryService inningsSummaryService;
    private final PushNotificationService pushNotificationService;
    private final DeliveryGenerator deliveryGenerator = new DeliveryGenerator();

    public BallSimulatorService(
            MatchRepository matchRepository,
            BallRepository ballRepository,
            AppSimulatorProperties properties,
            TransactionTemplate transactionTemplate,
            BallWebSocketHub webSocketHub,
            MatchLockRegistry matchLockRegistry,
            OverScoringService overScoringService,
            CommentaryUpgradeService commentaryUpgradeService,
            InningsSummaryService inningsSummaryService,
            PushNotificationService pushNotificationService
    ) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
        this.webSocketHub = webSocketHub;
        this.matchLockRegistry = matchLockRegistry;
        this.overScoringService = overScoringService;
        this.commentaryUpgradeService = commentaryUpgradeService;
        this.inningsSummaryService = inningsSummaryService;
        this.pushNotificationService = pushNotificationService;
    }

    /**
     * Generates and persists the next simulated delivery for the given match.
     * Synchronized per match outside the transaction so consecutive ticks and prediction
     * submissions always see committed state in strict order.
     */
    public BallResponse simulateNextBall(String matchId) {
        return matchLockRegistry.withLock(matchId, () ->
                transactionTemplate.execute(status -> stepMatchTransactional(matchId))
        );
    }

    public int pruneOldCycles(String matchId) {
        Integer deleted = matchLockRegistry.withLock(matchId, () ->
                transactionTemplate.execute(status -> {
                    Match match = matchRepository.findById(matchId).orElse(null);
                    if (match == null) {
                        return 0;
                    }
                    int minCycleToKeep = minCycleToKeep(match.getCurrentCycle(), properties.retainCycles());
                    return ballRepository.deleteOldCycles(matchId, minCycleToKeep);
                })
        );
        return deleted == null ? 0 : deleted;
    }

    private BallResponse stepMatchTransactional(String matchId) {
        Match match = matchRepository.findByIdForUpdate(matchId)
                .orElseThrow(() -> new MatchNotFoundException(matchId));

        int currentCycle = match.getCurrentCycle();
        List<Ball> cycleBalls = ballRepository.findByMatchIdAndCycleOrderBySeqAsc(matchId, currentCycle);

        CricketMatchEngine engine = CricketMatchEngine.replay(
                match.getTeamOne(),
                match.getTeamTwo(),
                match.getTotalOvers(),
                currentCycle,
                cycleBalls
        );

        if (engine.isCycleComplete()) {
            int nextCycle = currentCycle + 1;
            match.setCurrentCycle(nextCycle);
            int minCycleToKeep = minCycleToKeep(nextCycle, properties.retainCycles());
            int pruned = ballRepository.deleteOldCycles(matchId, minCycleToKeep);
            if (pruned > 0) {
                log.info("Pruned {} old ball rows for match '{}' (keeping cycle >= {})",
                        pruned, matchId, minCycleToKeep);
            }
            engine = new CricketMatchEngine(match.getTeamOne(), match.getTeamTwo(), match.getTotalOvers(), nextCycle);
        }

        engine.advanceIfInningsBreak();

        int maxBallSeq = ballRepository.findMaxSeqByMatchId(matchId);
        int nextSeq = Math.max(match.getLastSeq(), maxBallSeq) + 1;

        DeliveryOutcome outcome = deliveryGenerator.nextOutcome(
                engine.getStriker(),
                engine.getNonStriker(),
                engine.getBowler()
        );
        Ball ball = engine.recordDelivery(matchId, nextSeq, outcome);
        Ball saved = ballRepository.save(ball);

        match.setLastSeq(nextSeq);
        matchRepository.save(match);

        boolean inningsFinished = engine.isInningsFinished();
        boolean overFinished = inningsFinished
                || (saved.isLegalBall() && engine.getLegalBallsInOver() == 0);
        CompletedOver completedOver = overFinished
                ? new CompletedOver(saved.getCycle(), saved.getInnings(), saved.getOverNo())
                : null;
        CompletedInnings completedInnings = inningsFinished
                ? new CompletedInnings(saved.getCycle(), saved.getInnings())
                : null;

        BallResponse response = BallResponse.from(saved);
        publishAfterCommit(matchId, response, completedOver, completedInnings);
        return response;
    }

    private void publishAfterCommit(
            String matchId,
            BallResponse ball,
            CompletedOver completedOver,
            CompletedInnings completedInnings
    ) {
        Runnable dispatch = () -> {
            webSocketHub.publishBall(matchId, ball);
            commentaryUpgradeService.upgradeBallCommentaryAsync(matchId, ball);
            if (ball.isWicket()) {
                pushNotificationService.notifyWicketAsync(matchId, ball);
            }
            if (completedOver != null) {
                overScoringService.scoreCompletedOverAsync(
                        matchId,
                        completedOver.cycle(),
                        completedOver.innings(),
                        completedOver.overNo()
                );
            }
            if (completedInnings != null) {
                inningsSummaryService.generateInningsSummaryAsync(
                        matchId,
                        completedInnings.cycle(),
                        completedInnings.innings()
                );
            }
        };

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch.run();
                }
            });
        } else {
            dispatch.run();
        }
    }

    private record CompletedOver(int cycle, int innings, int overNo) {
    }

    private record CompletedInnings(int cycle, int innings) {
    }

    static int minCycleToKeep(int currentCycle, int retainCycles) {
        int keep = Math.max(1, retainCycles);
        return Math.max(1, currentCycle - keep + 1);
    }
}
