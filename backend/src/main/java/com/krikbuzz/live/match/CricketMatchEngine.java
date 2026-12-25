package com.krikbuzz.live.match;

import com.krikbuzz.live.match.MatchDtos.InningsSummaryResponse;
import com.krikbuzz.live.match.MatchDtos.ScoreboardResponse;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Pure cricket scoring and state machine for a single 2-innings match cycle.
 * Replaying persisted balls of the current cycle reconstructs exact live state after restarts.
 */
public class CricketMatchEngine {

    private static final int MAX_WICKETS = 10;
    private static final int LEGAL_BALLS_PER_OVER = 6;

    private final String teamOne;
    private final String teamTwo;
    private final int totalOvers;
    private final int maxLegalBalls;
    private final int cycle;

    private int innings = 1;
    private int runs = 0;
    private int wickets = 0;
    private int legalBalls = 0;
    private int overNo = 0;
    private int legalBallsInOver = 0;
    private boolean currentOverStarted = false;

    private List<String> battingOrder;
    private List<String> bowlingOrder;
    private String striker;
    private String nonStriker;
    private int nextBatterIndex;
    private int bowlerIndex;
    private String bowler;

    private Integer target = null;
    private boolean inningsFinished = false;
    private boolean cycleComplete = false;
    private boolean hasAnyBallInCycle = false;

    private InningsSummaryResponse firstInningsSummary = null;
    private InningsSummaryResponse secondInningsSummary = null;

    public CricketMatchEngine(String teamOne, String teamTwo, int totalOvers, int cycle) {
        this.teamOne = teamOne;
        this.teamTwo = teamTwo;
        this.totalOvers = totalOvers;
        this.maxLegalBalls = totalOvers * LEGAL_BALLS_PER_OVER;
        this.cycle = cycle;
        startInnings(1, null);
    }

    public static CricketMatchEngine replay(
            String teamOne,
            String teamTwo,
            int totalOvers,
            int cycle,
            List<Ball> cycleBalls
    ) {
        CricketMatchEngine engine = new CricketMatchEngine(teamOne, teamTwo, totalOvers, cycle);
        for (Ball ball : cycleBalls) {
            engine.applyPersistedBall(ball);
        }
        return engine;
    }

    private void startInnings(int nextInnings, Integer nextTarget) {
        this.innings = nextInnings;
        this.runs = 0;
        this.wickets = 0;
        this.legalBalls = 0;
        this.overNo = 0;
        this.legalBallsInOver = 0;
        this.currentOverStarted = false;
        this.target = nextTarget;
        this.inningsFinished = false;

        this.battingOrder = CricketTeamLineups.battersForInnings(nextInnings);
        this.bowlingOrder = CricketTeamLineups.bowlersForInnings(nextInnings);
        this.striker = battingOrder.get(0);
        this.nonStriker = battingOrder.get(1);
        this.nextBatterIndex = 2;
        this.bowlerIndex = 0;
        this.bowler = bowlingOrder.get(0);
    }

    /**
     * Prepares engine for the next delivery. Call this before {@link #recordDelivery}.
     * Returns true if the cycle is already complete and a new cycle should begin.
     */
    public boolean isCycleComplete() {
        return cycleComplete;
    }

    public boolean isInningsFinished() {
        return inningsFinished;
    }

    public int getCycle() {
        return cycle;
    }

    public int getInnings() {
        return innings;
    }

    public int getRuns() {
        return runs;
    }

    public int getWickets() {
        return wickets;
    }

    public int getLegalBalls() {
        return legalBalls;
    }

    public int getOverNo() {
        return overNo;
    }

    public int getLegalBallsInOver() {
        return legalBallsInOver;
    }

    public boolean isCurrentOverStarted() {
        return currentOverStarted;
    }

    public String getStriker() {
        return striker;
    }

    public String getNonStriker() {
        return nonStriker;
    }

    public String getBowler() {
        return bowler;
    }

    public Integer getTarget() {
        return target;
    }

    /**
     * Transitions from a finished first innings into the start of the second innings
     * so callers reading striker/non-striker/bowler before generating the next delivery
     * see the incoming innings' opening lineup.
     */
    public void advanceIfInningsBreak() {
        if (inningsFinished && innings == 1) {
            startInnings(2, firstInningsSummary.runs() + 1);
        }
    }

    public Ball recordDelivery(String matchId, int seq, DeliveryOutcome outcome) {
        if (cycleComplete) {
            throw new IllegalStateException("Cycle " + cycle + " is already complete; start next cycle first");
        }
        advanceIfInningsBreak();
        if (inningsFinished) {
            throw new IllegalStateException("Cycle " + cycle + " is already complete; start next cycle first");
        }

        int deliveryInnings = this.innings;
        int deliveryOverNo = this.overNo;
        int deliveryBallInOver = this.legalBallsInOver + 1;
        String deliveryBatter = this.striker;
        String deliveryNonStriker = this.nonStriker;
        String deliveryBowler = this.bowler;
        boolean legal = outcome.isLegal();
        String dismissedPlayer = outcome.wicket()
                ? (outcome.dismissedNonStriker() ? deliveryNonStriker : deliveryBatter)
                : null;

        Ball ball = new Ball(
                matchId,
                seq,
                cycle,
                deliveryInnings,
                deliveryOverNo,
                deliveryBallInOver,
                outcome.runs(),
                outcome.extras(),
                outcome.extraType(),
                legal,
                outcome.wicket(),
                outcome.wicketType(),
                deliveryBatter,
                deliveryNonStriker,
                deliveryBowler,
                dismissedPlayer,
                outcome.commentary()
        );

        applyDeliveryInternal(
                outcome.runs(),
                outcome.extras(),
                outcome.extraType(),
                legal,
                outcome.wicket(),
                dismissedPlayer
        );

        return ball;
    }

    private void applyPersistedBall(Ball ball) {
        if (ball.getInnings() == 2 && this.innings == 1) {
            if (firstInningsSummary == null) {
                firstInningsSummary = buildCurrentInningsSummary();
            }
            startInnings(2, firstInningsSummary.runs() + 1);
        }
        applyDeliveryInternal(
                ball.getRunsScored(),
                ball.getExtras(),
                ball.getExtraType(),
                ball.isLegalBall(),
                ball.isWicket(),
                ball.getDismissedPlayer()
        );
    }

    private void applyDeliveryInternal(
            int batterRuns,
            int extras,
            String extraType,
            boolean legal,
            boolean isWicket,
            String dismissedPlayer
    ) {
        hasAnyBallInCycle = true;
        currentOverStarted = true;
        runs += batterRuns + extras;

        int physicalRunsCrossed = computePhysicalRunsCrossed(batterRuns, extras, extraType);
        if (physicalRunsCrossed % 2 == 1) {
            swapStrike();
        }

        if (isWicket && wickets < MAX_WICKETS) {
            wickets++;
            if (wickets < MAX_WICKETS && nextBatterIndex < battingOrder.size()) {
                String incoming = battingOrder.get(nextBatterIndex++);
                if (dismissedPlayer != null && dismissedPlayer.equals(nonStriker)) {
                    nonStriker = incoming;
                } else {
                    striker = incoming;
                }
            }
        }

        if (legal) {
            legalBalls++;
            legalBallsInOver++;
        }

        boolean targetChased = (innings == 2 && target != null && runs >= target);
        boolean allOut = wickets >= MAX_WICKETS;
        boolean oversComplete = legalBalls >= maxLegalBalls;

        if (targetChased || allOut || oversComplete) {
            inningsFinished = true;
            if (innings == 1) {
                firstInningsSummary = buildCurrentInningsSummary();
                target = firstInningsSummary.runs() + 1;
            } else {
                secondInningsSummary = buildCurrentInningsSummary();
                cycleComplete = true;
            }
            return;
        }

        if (legal && legalBallsInOver == LEGAL_BALLS_PER_OVER) {
            overNo++;
            legalBallsInOver = 0;
            currentOverStarted = false;
            swapStrike();
            bowlerIndex = (bowlerIndex + 1) % bowlingOrder.size();
            bowler = bowlingOrder.get(bowlerIndex);
        }
    }

    private int computePhysicalRunsCrossed(int batterRuns, int extras, String extraType) {
        if ("WIDE".equals(extraType)) {
            return Math.max(0, extras - 1);
        }
        if ("NO_BALL".equals(extraType)) {
            return batterRuns + Math.max(0, extras - 1);
        }
        if ("BYE".equals(extraType) || "LEG_BYE".equals(extraType)) {
            return extras;
        }
        return batterRuns;
    }

    private void swapStrike() {
        String temp = striker;
        striker = nonStriker;
        nonStriker = temp;
    }

    private String currentBattingTeam() {
        return innings == 1 ? teamOne : teamTwo;
    }

    private String currentBowlingTeam() {
        return innings == 1 ? teamTwo : teamOne;
    }

    private InningsSummaryResponse buildCurrentInningsSummary() {
        return new InningsSummaryResponse(
                innings,
                currentBattingTeam(),
                currentBowlingTeam(),
                runs,
                wickets,
                legalBalls,
                formatOvers(legalBalls),
                calculateRunRate(runs, legalBalls)
        );
    }

    public ScoreboardResponse toScoreboard(int lastSeq) {
        String status;
        String result = null;
        if (!hasAnyBallInCycle) {
            status = "WAITING";
        } else if (cycleComplete) {
            status = "COMPLETED";
            result = buildResultText();
        } else if (inningsFinished && innings == 1) {
            status = "INNINGS_BREAK";
        } else {
            status = "LIVE";
        }

        int ballsRemaining = Math.max(0, maxLegalBalls - legalBalls);
        Integer runsRequired = null;
        Double requiredRunRate = null;
        if (innings == 2 && target != null) {
            runsRequired = Math.max(0, target - runs);
            if (runsRequired == 0) {
                requiredRunRate = 0.0;
            } else if (ballsRemaining > 0) {
                requiredRunRate = calculateRunRate(runsRequired, ballsRemaining);
            }
        }

        return new ScoreboardResponse(
                cycle,
                innings,
                currentBattingTeam(),
                currentBowlingTeam(),
                runs,
                wickets,
                legalBalls,
                formatOvers(legalBalls),
                totalOvers,
                calculateRunRate(runs, legalBalls),
                target,
                requiredRunRate,
                runsRequired,
                ballsRemaining,
                striker,
                nonStriker,
                bowler,
                status,
                result,
                lastSeq,
                firstInningsSummary,
                secondInningsSummary,
                overNo,
                currentOverStarted
        );
    }

    private String buildResultText() {
        if (firstInningsSummary == null || secondInningsSummary == null) {
            return null;
        }
        int firstRuns = firstInningsSummary.runs();
        int secondRuns = secondInningsSummary.runs();
        if (secondRuns > firstRuns) {
            int wicketsLeft = MAX_WICKETS - secondInningsSummary.wickets();
            return teamTwo + " won by " + wicketsLeft + (wicketsLeft == 1 ? " wicket" : " wickets");
        }
        if (secondRuns == firstRuns) {
            return "Match tied";
        }
        int margin = firstRuns - secondRuns;
        return teamOne + " won by " + margin + (margin == 1 ? " run" : " runs");
    }

    public static String formatOvers(int legalBalls) {
        int completedOvers = legalBalls / LEGAL_BALLS_PER_OVER;
        int balls = legalBalls % LEGAL_BALLS_PER_OVER;
        return completedOvers + "." + balls;
    }

    public static double calculateRunRate(int runs, int legalBalls) {
        if (legalBalls <= 0) {
            return 0.0;
        }
        return BigDecimal.valueOf(runs)
                .multiply(BigDecimal.valueOf(LEGAL_BALLS_PER_OVER))
                .divide(BigDecimal.valueOf(legalBalls), 2, RoundingMode.HALF_UP)
                .doubleValue();
    }
}
