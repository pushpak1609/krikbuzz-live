package com.krikbuzz.live.match;

import java.time.Instant;
import java.util.List;

public final class MatchDtos {

    private MatchDtos() {
    }

    public record MatchesResponse(List<MatchSummaryResponse> matches) {
    }

    public record MatchSummaryResponse(
            String id,
            String teamOne,
            String teamTwo,
            int totalOvers,
            int currentCycle,
            int lastSeq,
            ScoreboardResponse scoreboard
    ) {
    }

    public record InningsSummaryResponse(
            int innings,
            String battingTeam,
            String bowlingTeam,
            int runs,
            int wickets,
            int legalBalls,
            String overs,
            double runRate
    ) {
    }

    public record ScoreboardResponse(
            int cycle,
            int innings,
            String battingTeam,
            String bowlingTeam,
            int runs,
            int wickets,
            int legalBalls,
            String overs,
            int totalOvers,
            double runRate,
            Integer target,
            Double requiredRunRate,
            Integer runsRequired,
            int ballsRemaining,
            String striker,
            String nonStriker,
            String bowler,
            String status,
            String result,
            int lastSeq,
            InningsSummaryResponse firstInnings,
            InningsSummaryResponse secondInnings,
            int currentOverNo,
            boolean currentOverStarted
    ) {
    }

    public record BallsResponse(List<BallResponse> balls) {
    }

    public record BallResponse(
            int seq,
            int cycle,
            int innings,
            int over,
            int ballInOver,
            String overDisplay,
            String batter,
            String nonStriker,
            String bowler,
            int runs,
            int extras,
            String extraType,
            boolean isLegal,
            boolean isWicket,
            String wicketType,
            String dismissedPlayer,
            String commentary,
            Instant createdAt
    ) {
        public static BallResponse from(Ball ball) {
            String overDisplay = ball.getOverNo() + "." + ball.getBallInOver();
            return new BallResponse(
                    ball.getSeq(),
                    ball.getCycle(),
                    ball.getInnings(),
                    ball.getOverNo(),
                    ball.getBallInOver(),
                    overDisplay,
                    ball.getBatsman(),
                    ball.getNonStriker(),
                    ball.getBowler(),
                    ball.getRunsScored(),
                    ball.getExtras(),
                    ball.getExtraType(),
                    ball.isLegalBall(),
                    ball.isWicket(),
                    ball.getWicketType(),
                    ball.getDismissedPlayer(),
                    ball.getCommentary(),
                    ball.getCreatedAt()
            );
        }
    }

    public record SimulateResponse(
            String status,
            String matchId,
            String message,
            BallResponse ball
    ) {
    }

    public record BallWsMessage(
            String type,
            String matchId,
            int seq,
            int cycle,
            int innings,
            int over,
            int ballInOver,
            String overDisplay,
            String batter,
            String nonStriker,
            String bowler,
            int runs,
            int extras,
            String extraType,
            boolean isLegal,
            boolean isWicket,
            String wicketType,
            String dismissedPlayer,
            String commentary,
            Instant createdAt
    ) {
        public static BallWsMessage from(String matchId, BallResponse ball) {
            return new BallWsMessage(
                    "ball",
                    matchId,
                    ball.seq(),
                    ball.cycle(),
                    ball.innings(),
                    ball.over(),
                    ball.ballInOver(),
                    ball.overDisplay(),
                    ball.batter(),
                    ball.nonStriker(),
                    ball.bowler(),
                    ball.runs(),
                    ball.extras(),
                    ball.extraType(),
                    ball.isLegal(),
                    ball.isWicket(),
                    ball.wicketType(),
                    ball.dismissedPlayer(),
                    ball.commentary(),
                    ball.createdAt()
            );
        }
    }
}
