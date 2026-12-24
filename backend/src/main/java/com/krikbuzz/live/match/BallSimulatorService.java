package com.krikbuzz.live.match;

import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class BallSimulatorService {

    private static final Logger log = LoggerFactory.getLogger(BallSimulatorService.class);

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;
    private final AppSimulatorProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final BallWebSocketHub webSocketHub;
    private final DeliveryGenerator deliveryGenerator = new DeliveryGenerator();
    private final ConcurrentHashMap<String, Object> matchLocks = new ConcurrentHashMap<>();

    public BallSimulatorService(
            MatchRepository matchRepository,
            BallRepository ballRepository,
            AppSimulatorProperties properties,
            TransactionTemplate transactionTemplate,
            BallWebSocketHub webSocketHub
    ) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
        this.webSocketHub = webSocketHub;
    }

    /**
     * Generates and persists the next simulated delivery for the given match.
     * Synchronized per match outside the transaction so consecutive ticks always commit
     * before the next tick reads state and assigns the next strictly increasing seq.
     */
    public BallResponse simulateNextBall(String matchId) {
        Object lock = matchLocks.computeIfAbsent(matchId, ignored -> new Object());
        synchronized (lock) {
            return transactionTemplate.execute(status -> stepMatchTransactional(matchId));
        }
    }

    public int pruneOldCycles(String matchId) {
        Object lock = matchLocks.computeIfAbsent(matchId, ignored -> new Object());
        synchronized (lock) {
            Integer deleted = transactionTemplate.execute(status -> {
                Match match = matchRepository.findById(matchId).orElse(null);
                if (match == null) {
                    return 0;
                }
                int minCycleToKeep = minCycleToKeep(match.getCurrentCycle(), properties.retainCycles());
                return ballRepository.deleteOldCycles(matchId, minCycleToKeep);
            });
            return deleted == null ? 0 : deleted;
        }
    }

    private BallResponse stepMatchTransactional(String matchId) {
        Match match = matchRepository.findById(matchId)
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

        BallResponse response = BallResponse.from(saved);
        publishAfterCommit(matchId, response);
        return response;
    }

    private void publishAfterCommit(String matchId, BallResponse ball) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    webSocketHub.publishBall(matchId, ball);
                }
            });
        } else {
            webSocketHub.publishBall(matchId, ball);
        }
    }

    static int minCycleToKeep(int currentCycle, int retainCycles) {
        int keep = Math.max(1, retainCycles);
        return Math.max(1, currentCycle - keep + 1);
    }
}
