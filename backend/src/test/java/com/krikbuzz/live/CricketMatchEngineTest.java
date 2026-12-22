package com.krikbuzz.live;

import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.CricketMatchEngine;
import com.krikbuzz.live.match.CricketTeamLineups;
import com.krikbuzz.live.match.DeliveryOutcome;
import com.krikbuzz.live.match.MatchDtos.ScoreboardResponse;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CricketMatchEngineTest {

    @Test
    void widesAndNoBallsAreNotLegalBallsAndDoNotAdvanceOver() {
        CricketMatchEngine engine = new CricketMatchEngine("Team A", "Team B", 20, 1);
        String opener1 = engine.getStriker();
        String opener2 = engine.getNonStriker();

        Ball b1 = engine.recordDelivery("demo", 1, DeliveryOutcome.wide(1, "wide"));
        assertThat(b1.isLegalBall()).isFalse();
        assertThat(b1.getExtras()).isEqualTo(1);
        assertThat(b1.getRunsScored()).isEqualTo(0);
        assertThat(b1.getBallInOver()).isEqualTo(1);
        assertThat(engine.getLegalBalls()).isEqualTo(0);
        assertThat(engine.getRuns()).isEqualTo(1);
        assertThat(engine.getStriker()).isEqualTo(opener1);

        Ball b2 = engine.recordDelivery("demo", 2, DeliveryOutcome.noBall(4, 1, "no ball four"));
        assertThat(b2.isLegalBall()).isFalse();
        assertThat(b2.getRunsScored()).isEqualTo(4);
        assertThat(b2.getExtras()).isEqualTo(1);
        assertThat(b2.getBallInOver()).isEqualTo(1);
        assertThat(engine.getLegalBalls()).isEqualTo(0);
        assertThat(engine.getRuns()).isEqualTo(6);
        assertThat(engine.getStriker()).isEqualTo(opener1);

        Ball b3 = engine.recordDelivery("demo", 3, DeliveryOutcome.legalRuns(2, "two"));
        assertThat(b3.isLegalBall()).isTrue();
        assertThat(b3.getBallInOver()).isEqualTo(1);
        assertThat(engine.getLegalBalls()).isEqualTo(1);
        assertThat(engine.getRuns()).isEqualTo(8);
        assertThat(engine.getStriker()).isEqualTo(opener1);
        assertThat(engine.getNonStriker()).isEqualTo(opener2);

        ScoreboardResponse sb = engine.toScoreboard(3);
        assertThat(sb.overs()).isEqualTo("0.1");
        assertThat(sb.runRate()).isEqualTo(48.0);
    }

    @Test
    void strikeRotatesOnOddRunsExtrasAndEndOfOver() {
        CricketMatchEngine engine = new CricketMatchEngine("Team A", "Team B", 20, 1);
        String opener1 = engine.getStriker();
        String opener2 = engine.getNonStriker();
        String firstBowler = engine.getBowler();

        // 1 run -> swap
        engine.recordDelivery("demo", 1, DeliveryOutcome.legalRuns(1, "single"));
        assertThat(engine.getStriker()).isEqualTo(opener2);
        assertThat(engine.getNonStriker()).isEqualTo(opener1);

        // 2 wides (1 penalty + 1 crossed) -> swap back, still 1 legal ball
        engine.recordDelivery("demo", 2, DeliveryOutcome.wide(2, "two wides"));
        assertThat(engine.getLegalBalls()).isEqualTo(1);
        assertThat(engine.getStriker()).isEqualTo(opener1);

        // No ball with 1 run off bat -> swap, still 1 legal ball
        engine.recordDelivery("demo", 3, DeliveryOutcome.noBall(1, 1, "nb single"));
        assertThat(engine.getLegalBalls()).isEqualTo(1);
        assertThat(engine.getStriker()).isEqualTo(opener2);

        // 1 leg-bye -> swap, 2 legal balls
        engine.recordDelivery("demo", 4, DeliveryOutcome.legBye(1, "leg bye"));
        assertThat(engine.getLegalBalls()).isEqualTo(2);
        assertThat(engine.getStriker()).isEqualTo(opener1);

        // Dots for balls 3, 4, 5
        engine.recordDelivery("demo", 5, DeliveryOutcome.legalRuns(0, "dot"));
        engine.recordDelivery("demo", 6, DeliveryOutcome.legalRuns(0, "dot"));
        engine.recordDelivery("demo", 7, DeliveryOutcome.legalRuns(0, "dot"));
        assertThat(engine.getStriker()).isEqualTo(opener1);

        // Ball 6: 1 run -> batters cross (opener2 on strike), then end-of-over swaps back (opener1 on strike!)
        engine.recordDelivery("demo", 8, DeliveryOutcome.legalRuns(1, "single on final ball"));
        assertThat(engine.getLegalBalls()).isEqualTo(6);
        assertThat(engine.getOverNo()).isEqualTo(1);
        assertThat(engine.getStriker()).isEqualTo(opener1);
        assertThat(engine.getBowler()).isNotEqualTo(firstBowler);
        assertThat(engine.toScoreboard(8).overs()).isEqualTo("1.0");
    }

    @Test
    void runOutDismissesCorrectPlayerAndTenWicketsEndsInnings() {
        CricketMatchEngine engine = new CricketMatchEngine("Team A", "Team B", 20, 1);
        String opener1 = engine.getStriker();
        String opener2 = engine.getNonStriker();
        String thirdBatter = CricketTeamLineups.TEAM_ONE_BATTERS.get(2);

        // Run out non-striker without crossing -> non-striker replaced, opener1 stays on strike
        Ball runOut = engine.recordDelivery("demo", 1, DeliveryOutcome.runOut(0, true, "run out"));
        assertThat(runOut.isWicket()).isTrue();
        assertThat(runOut.getDismissedPlayer()).isEqualTo(opener2);
        assertThat(engine.getStriker()).isEqualTo(opener1);
        assertThat(engine.getNonStriker()).isEqualTo(thirdBatter);
        assertThat(engine.getWickets()).isEqualTo(1);

        // Take 9 more wickets -> innings ends at 10 wickets (all out)
        int seq = 2;
        for (int i = 0; i < 9; i++) {
            Ball w = engine.recordDelivery("demo", seq++, DeliveryOutcome.wicket("BOWLED", "bowled"));
            assertThat(w.getDismissedPlayer()).isEqualTo(w.getBatsman());
        }

        assertThat(engine.getWickets()).isEqualTo(10);
        assertThat(engine.isInningsFinished()).isTrue();
        assertThat(engine.getLegalBalls()).isEqualTo(10);
        assertThat(engine.getTarget()).isEqualTo(1);

        ScoreboardResponse sb = engine.toScoreboard(seq - 1);
        assertThat(sb.status()).isEqualTo("INNINGS_BREAK");
        assertThat(sb.target()).isEqualTo(1);
    }

    @Test
    void chasedTargetEndsSecondInningsAndReplayMatchesExactState() {
        CricketMatchEngine engine = new CricketMatchEngine("Mumbai Strikers", "Bangalore Royals", 1, 1);
        List<Ball> history = new ArrayList<>();
        int seq = 1;

        // First innings: 1 over, score 7 runs
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(4, "four")));
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(0, "dot")));
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(1, "one")));
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(2, "two")));
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(0, "dot")));
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(0, "dot")));

        assertThat(engine.isInningsFinished()).isTrue();
        assertThat(engine.getTarget()).isEqualTo(8);

        // Second innings: chase 8 in 2 balls (6 + 4 = 10 >= 8)
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(6, "six")));
        // Verify replay mid-chase matches live engine
        CricketMatchEngine replayedMidChase = CricketMatchEngine.replay("Mumbai Strikers", "Bangalore Royals", 1, 1, history);
        assertThat(replayedMidChase.getInnings()).isEqualTo(2);
        assertThat(replayedMidChase.getRuns()).isEqualTo(6);
        assertThat(replayedMidChase.getTarget()).isEqualTo(8);
        assertThat(replayedMidChase.getLegalBalls()).isEqualTo(1);
        assertThat(replayedMidChase.getStriker()).isEqualTo(engine.getStriker());
        assertThat(replayedMidChase.getBowler()).isEqualTo(engine.getBowler());

        // Chase completed on ball 2
        history.add(engine.recordDelivery("demo", seq++, DeliveryOutcome.legalRuns(4, "four to win")));
        assertThat(engine.isCycleComplete()).isTrue();
        assertThat(engine.getLegalBalls()).isEqualTo(2);
        assertThat(engine.getRuns()).isEqualTo(10);

        ScoreboardResponse sb = engine.toScoreboard(seq - 1);
        assertThat(sb.status()).isEqualTo("COMPLETED");
        assertThat(sb.result()).isEqualTo("Bangalore Royals won by 10 wickets");
        assertThat(sb.overs()).isEqualTo("0.2");
        assertThat(sb.runRate()).isEqualTo(30.0);
        assertThat(sb.runsRequired()).isEqualTo(0);
    }
}
