package com.krikbuzz.live;

import com.krikbuzz.live.ai.MatchStatQuery;
import com.krikbuzz.live.ai.MatchStatsService;
import com.krikbuzz.live.ai.MatchStatsService.ComputedFacts;
import com.krikbuzz.live.ai.MatchStatsService.InningsComputedFacts;
import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.prediction.PredictionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MatchStatsServiceTest {

    private MatchRepository matchRepository;
    private BallRepository ballRepository;
    private MatchStatsService service;

    @BeforeEach
    void setUp() {
        matchRepository = mock(MatchRepository.class);
        ballRepository = mock(BallRepository.class);
        PredictionService predictionService = mock(PredictionService.class);
        service = new MatchStatsService(matchRepository, ballRepository, predictionService);
    }

    @Test
    void picksHighestScoringOverAndBreaksTiesByEarliestOver() {
        Match match = new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 20);
        when(matchRepository.findById("demo")).thenReturn(Optional.of(match));

        List<Ball> balls = new ArrayList<>();
        int seq = 1;
        // Over 1 (overNo=0): 12 runs
        balls.addAll(sixLegalBalls(seq, 1, 0, new int[]{2, 2, 2, 2, 2, 2}, "Rohan Sharma", "Varun Shetty", false));
        seq += 6;
        // Over 4 (overNo=3): 24 runs (BIGGEST over, tied with over 10 -> earliest over 4 must win)
        balls.addAll(sixLegalBalls(seq, 1, 3, new int[]{4, 4, 4, 4, 4, 4}, "Rohan Sharma", "Varun Shetty", false));
        seq += 6;
        // Over 10 (overNo=9): 24 runs (tied with over 4)
        balls.addAll(sixLegalBalls(seq, 1, 9, new int[]{4, 4, 4, 4, 4, 4}, "Rohan Sharma", "Varun Shetty", false));
        seq += 6;
        // Over 17 (overNo=16): 5 runs (LOWEST over — old bug picked this!)
        balls.addAll(sixLegalBalls(seq, 1, 16, new int[]{1, 1, 1, 1, 1, 0}, "Rohan Sharma", "Varun Shetty", true));

        when(ballRepository.findByMatchIdAndCycleOrderBySeqAsc("demo", 1)).thenReturn(balls);

        InningsComputedFacts facts = service.computeInningsFacts("demo", 1, 1);
        @SuppressWarnings("unchecked")
        Map<String, Object> bestOver = (Map<String, Object>) facts.factsMap().get("bestOver");
        assertThat(bestOver.get("overNumber")).isEqualTo(4);
        assertThat(bestOver.get("runs")).isEqualTo(24);
        assertThat(facts.templateHighlights().get(2))
                .contains("over 4 went for 24 runs")
                .doesNotContain("over 17");

        ComputedFacts bestOverQuery = service.computeFacts("demo", MatchStatQuery.BEST_OVER, 1, null);
        assertThat(bestOverQuery.templateAnswer())
                .contains("over 4 with 24 runs")
                .doesNotContain("over 17");
    }

    @Test
    void usesSingularAndPluralCorrectlyForOneSixOneFourOneRunAndOneWicket() {
        Match match = new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 1);
        when(matchRepository.findById("demo")).thenReturn(Optional.of(match));

        List<Ball> balls = List.of(
                new Ball("demo", 1, 1, 1, 0, 1, 6, 0, null, true, false, null,
                        "Rohan Sharma", "Aarav Mehta", "Varun Shetty", null, "SIX"),
                new Ball("demo", 2, 1, 1, 0, 2, 4, 0, null, true, false, null,
                        "Rohan Sharma", "Aarav Mehta", "Varun Shetty", null, "FOUR"),
                new Ball("demo", 3, 1, 1, 0, 3, 0, 1, "WIDE", false, false, null,
                        "Rohan Sharma", "Aarav Mehta", "Varun Shetty", null, "Wide"),
                new Ball("demo", 4, 1, 1, 0, 3, 0, 0, null, true, true, "BOWLED",
                        "Rohan Sharma", "Aarav Mehta", "Varun Shetty", "Rohan Sharma", "OUT")
        );
        when(ballRepository.findByMatchIdAndCycleOrderBySeqAsc("demo", 1)).thenReturn(balls);

        InningsComputedFacts facts = service.computeInningsFacts("demo", 1, 1);
        assertThat(facts.templateHighlights().get(0))
                .contains("1 four, 1 six")
                .doesNotContain("1 fours", "1 sixes");
        assertThat(facts.templateHighlights().get(2))
                .contains("1 four and 1 six")
                .doesNotContain("1 fours", "1 sixes");

        ComputedFacts topBowler = service.computeFacts("demo", MatchStatQuery.TOP_BOWLER, 1, null);
        assertThat(topBowler.templateAnswer())
                .contains("1 wicket ")
                .doesNotContain("1 wickets");

        ComputedFacts extras = service.computeFacts("demo", MatchStatQuery.EXTRAS_BREAKDOWN, 1, null);
        assertThat(extras.templateAnswer())
                .contains("1 wide,")
                .doesNotContain("1 wides");

        ComputedFacts topScorer = service.computeFacts("demo", MatchStatQuery.TOP_SCORER, 1, null);
        assertThat(topScorer.templateAnswer())
                .contains("1 four, 1 six")
                .doesNotContain("1 fours", "1 sixes");
    }

    private static List<Ball> sixLegalBalls(
            int startSeq,
            int innings,
            int overNo,
            int[] runs,
            String batter,
            String bowler,
            boolean wicketOnLast
    ) {
        List<Ball> list = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            boolean isWicket = wicketOnLast && i == 5;
            list.add(new Ball(
                    "demo", startSeq + i, 1, innings, overNo, i + 1,
                    runs[i], 0, null, true, isWicket,
                    isWicket ? "BOWLED" : null,
                    batter, "Aarav Mehta", bowler,
                    isWicket ? batter : null,
                    "call"
            ));
        }
        return list;
    }
}
