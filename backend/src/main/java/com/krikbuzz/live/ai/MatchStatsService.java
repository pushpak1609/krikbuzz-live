package com.krikbuzz.live.ai;

import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.CricketMatchEngine;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchDtos.ScoreboardResponse;
import com.krikbuzz.live.match.MatchNotFoundException;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.prediction.PredictionDtos.LeaderboardEntryResponse;
import com.krikbuzz.live.prediction.PredictionDtos.LeaderboardResponse;
import com.krikbuzz.live.prediction.PredictionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Computes ALL cricket statistics deterministically from PostgreSQL ball rows.
 * Both the /ask endpoint and innings summaries rely on this service as the single
 * source of truth for numeric facts and grounded fallback templates.
 */
@Service
public class MatchStatsService {

    static final String UNSUPPORTED_REFUSAL =
            "I can only answer questions about this match using live database stats "
                    + "(score, run rate, chase target, batters, bowlers, wickets, boundaries, extras, overs, and leaderboard).";

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;
    private final PredictionService predictionService;

    public MatchStatsService(
            MatchRepository matchRepository,
            BallRepository ballRepository,
            PredictionService predictionService
    ) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
        this.predictionService = predictionService;
    }

    @Transactional(readOnly = true)
    public Set<String> getKnownPlayers(String matchId) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new MatchNotFoundException(matchId));
        List<Ball> balls = ballRepository.findByMatchIdAndCycleOrderBySeqAsc(matchId, match.getCurrentCycle());
        Set<String> players = new LinkedHashSet<>();
        for (Ball b : balls) {
            if (b.getBatsman() != null) players.add(b.getBatsman());
            if (b.getNonStriker() != null) players.add(b.getNonStriker());
            if (b.getBowler() != null) players.add(b.getBowler());
            if (b.getDismissedPlayer() != null) players.add(b.getDismissedPlayer());
        }
        return players;
    }

    @Transactional(readOnly = true)
    public ComputedFacts computeFacts(String matchId, MatchStatQuery intent, int inningsFilter, String playerName) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new MatchNotFoundException(matchId));

        if (intent == MatchStatQuery.UNSUPPORTED) {
            return ComputedFacts.refusal(UNSUPPORTED_REFUSAL);
        }

        if (intent == MatchStatQuery.PREDICTIONS_LEADERBOARD) {
            return computeLeaderboardFacts(matchId);
        }

        int cycle = match.getCurrentCycle();
        List<Ball> cycleBalls = ballRepository.findByMatchIdAndCycleOrderBySeqAsc(matchId, cycle);
        if (cycleBalls.isEmpty()) {
            return ComputedFacts.refusal("No balls have been bowled yet in cycle " + cycle + " for "
                    + match.getTeamOne() + " vs " + match.getTeamTwo() + ".");
        }

        int lastSeq = Math.max(match.getLastSeq(), cycleBalls.getLast().getSeq());
        CricketMatchEngine engine = CricketMatchEngine.replay(
                match.getTeamOne(), match.getTeamTwo(), match.getTotalOvers(), cycle, cycleBalls
        );
        ScoreboardResponse sb = engine.toScoreboard(lastSeq);

        List<Ball> scoped = (inningsFilter == 1 || inningsFilter == 2)
                ? cycleBalls.stream().filter(b -> b.getInnings() == inningsFilter).toList()
                : cycleBalls;
        if (scoped.isEmpty()) {
            return ComputedFacts.refusal("Innings " + inningsFilter + " has not started yet in cycle " + cycle + ".");
        }

        return switch (intent) {
            case SCORE_SUMMARY -> computeScoreSummary(match, sb, inningsFilter, scoped);
            case TOP_SCORER -> computeTopScorer(scoped, inningsFilter);
            case TOP_BOWLER -> computeTopBowler(scoped, inningsFilter);
            case MOST_SIXES -> computeMostBoundary(scoped, 6, inningsFilter);
            case MOST_FOURS -> computeMostBoundary(scoped, 4, inningsFilter);
            case PARTNERSHIP_AND_CREASE -> computeCreaseFacts(sb, cycleBalls);
            case BOUNDARIES_SUMMARY -> computeBoundariesSummary(scoped, inningsFilter);
            case EXTRAS_BREAKDOWN -> computeExtrasBreakdown(scoped, inningsFilter);
            case BEST_OVER -> computeBestOver(scoped, inningsFilter);
            case RECENT_BALLS -> computeRecentBalls(cycleBalls);
            case WICKETS_LIST -> computeWicketsList(scoped, inningsFilter);
            case RUN_RATE_AND_CHASE -> computeRunRateAndChase(sb);
            case PLAYER_STATS -> computePlayerStats(scoped, playerName, inningsFilter);
            case INNINGS_COMPARISON -> computeInningsComparison(sb);
            case PREDICTIONS_LEADERBOARD, UNSUPPORTED -> ComputedFacts.refusal(UNSUPPORTED_REFUSAL);
        };
    }

    @Transactional(readOnly = true)
    public InningsComputedFacts computeInningsFacts(String matchId, int cycle, int innings) {
        Match match = matchRepository.findById(matchId)
                .orElseThrow(() -> new MatchNotFoundException(matchId));
        List<Ball> cycleBalls = ballRepository.findByMatchIdAndCycleOrderBySeqAsc(matchId, cycle);
        List<Ball> innBalls = cycleBalls.stream()
                .filter(b -> b.getInnings() == innings)
                .toList();
        if (innBalls.isEmpty()) {
            throw new IllegalStateException("No balls found for match=" + matchId + " cycle=" + cycle + " innings=" + innings);
        }

        String battingTeam = innings == 1 ? match.getTeamOne() : match.getTeamTwo();
        String bowlingTeam = innings == 1 ? match.getTeamTwo() : match.getTeamOne();

        int runs = 0;
        int wickets = 0;
        int legalBalls = 0;
        int fours = 0;
        int sixes = 0;
        int extras = 0;
        for (Ball b : innBalls) {
            runs += b.getRunsScored() + b.getExtras();
            extras += b.getExtras();
            if (b.isWicket()) wickets++;
            if (b.isLegalBall()) legalBalls++;
            if (b.getRunsScored() == 4) fours++;
            if (b.getRunsScored() == 6) sixes++;
        }
        String overs = CricketMatchEngine.formatOvers(legalBalls);
        double runRate = CricketMatchEngine.calculateRunRate(runs, legalBalls);

        List<Ball> ballsUpToInnings = cycleBalls.stream()
                .filter(b -> b.getInnings() <= innings)
                .toList();
        CricketMatchEngine engine = CricketMatchEngine.replay(
                match.getTeamOne(), match.getTeamTwo(), match.getTotalOvers(), cycle, ballsUpToInnings
        );
        ScoreboardResponse sb = engine.toScoreboard(innBalls.getLast().getSeq());

        String endReason;
        if (innings == 2 && sb.target() != null && runs >= sb.target()) {
            endReason = "target chased";
        } else if (wickets >= 10) {
            endReason = "all out";
        } else {
            endReason = "overs completed";
        }

        BatterLine topBatter = aggregateBatters(innBalls).stream()
                .max(Comparator.comparingInt(BatterLine::runs)
                        .thenComparingInt(BatterLine::sixes)
                        .thenComparing(BatterLine::name, Comparator.reverseOrder()))
                .orElse(null);

        BowlerLine topBowler = aggregateBowlers(innBalls).stream()
                .max(Comparator.comparingInt(BowlerLine::wickets)
                        .thenComparing(Comparator.comparingDouble(BowlerLine::economy).reversed()))
                .orElse(null);

        OverLine bestOver = aggregateOvers(innBalls).stream()
                .max(Comparator.comparingInt(OverLine::runs)
                        .thenComparing(Comparator.comparingInt(OverLine::overNo).reversed()))
                .orElse(null);

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("innings", innings);
        facts.put("cycle", cycle);
        facts.put("battingTeam", battingTeam);
        facts.put("bowlingTeam", bowlingTeam);
        facts.put("runs", runs);
        facts.put("wickets", wickets);
        facts.put("overs", overs);
        facts.put("runRate", runRate);
        facts.put("endReason", endReason);
        facts.put("fours", fours);
        facts.put("sixes", sixes);
        facts.put("extras", extras);
        if (innings == 1) {
            facts.put("targetSet", runs + 1);
        } else if (sb.result() != null) {
            facts.put("result", sb.result());
        }
        if (topBatter != null) {
            facts.put("topBatter", Map.of(
                    "name", topBatter.name(),
                    "runs", topBatter.runs(),
                    "balls", topBatter.balls(),
                    "fours", topBatter.fours(),
                    "sixes", topBatter.sixes()
            ));
        }
        if (topBowler != null) {
            facts.put("topBowler", Map.of(
                    "name", topBowler.name(),
                    "wickets", topBowler.wickets(),
                    "runsConceded", topBowler.runsConceded(),
                    "overs", CricketMatchEngine.formatOvers(topBowler.legalBalls())
            ));
        }
        if (bestOver != null) {
            facts.put("bestOver", Map.of(
                    "overNumber", bestOver.overNo() + 1,
                    "runs", bestOver.runs()
            ));
        }

        // Grounded template summary & 3 highlights
        String templateSummary;
        if (innings == 1) {
            templateSummary = String.format(
                    "%s finished on %d/%d in %s overs (RR %s), setting %s a target of %d.",
                    battingTeam, runs, wickets, overs, formatDecimal(runRate), bowlingTeam, runs + 1
            );
        } else if (sb.result() != null) {
            templateSummary = String.format(
                    "%s made %d/%d in %s overs (RR %s). %s.",
                    battingTeam, runs, wickets, overs, formatDecimal(runRate), sb.result()
            );
        } else {
            templateSummary = String.format(
                    "%s finished on %d/%d in %s overs (RR %s, %s).",
                    battingTeam, runs, wickets, overs, formatDecimal(runRate), endReason
            );
        }

        String h1 = topBatter != null
                ? String.format("Top scorer: %s with %d off %d %s (%d %s, %d %s).",
                topBatter.name(), topBatter.runs(), topBatter.balls(),
                plural(topBatter.balls(), "ball", "balls"),
                topBatter.fours(), plural(topBatter.fours(), "four", "fours"),
                topBatter.sixes(), plural(topBatter.sixes(), "six", "sixes"))
                : String.format("Team total: %d/%d in %s overs.", runs, wickets, overs);

        String h2;
        if (topBowler != null && topBowler.wickets() > 0) {
            h2 = String.format("Best bowler: %s took %d/%d in %s overs.",
                    topBowler.name(), topBowler.wickets(), topBowler.runsConceded(),
                    CricketMatchEngine.formatOvers(topBowler.legalBalls()));
        } else if (bestOver != null) {
            h2 = String.format("Biggest over: Over %d produced %d %s.",
                    bestOver.overNo() + 1, bestOver.runs(),
                    plural(bestOver.runs(), "run", "runs"));
        } else {
            h2 = String.format("Bowling side conceded %d %s.", extras,
                    plural(extras, "extra", "extras"));
        }

        String h3;
        if (bestOver != null && topBowler != null && topBowler.wickets() > 0) {
            h3 = String.format("Boundaries & big over: %d %s and %d %s; over %d went for %d %s.",
                    fours, plural(fours, "four", "fours"),
                    sixes, plural(sixes, "six", "sixes"),
                    bestOver.overNo() + 1, bestOver.runs(),
                    plural(bestOver.runs(), "run", "runs"));
        } else {
            h3 = String.format("Innings tally: %d %s, %d %s, and %d %s.",
                    fours, plural(fours, "four", "fours"),
                    sixes, plural(sixes, "six", "sixes"),
                    extras, plural(extras, "extra", "extras"));
        }

        Set<BigDecimal> allowed = NumberGrounder.collectAllowedNumbers(facts);
        return new InningsComputedFacts(
                battingTeam,
                bowlingTeam,
                runs,
                wickets,
                overs,
                facts,
                allowed,
                templateSummary,
                List.of(h1, h2, h3)
        );
    }

    private ComputedFacts computeLeaderboardFacts(String matchId) {
        LeaderboardResponse lb = predictionService.getLeaderboard(matchId, null);
        if (lb.entries().isEmpty()) {
            return ComputedFacts.refusal("No prediction scores are on the leaderboard yet.");
        }
        List<Map<String, Object>> top = lb.entries().stream().limit(3).map(this::toLeaderMap).toList();
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("totalScoredPredictions", lb.totalScoredPredictions());
        facts.put("leaders", top);

        LeaderboardEntryResponse first = lb.entries().getFirst();
        String template = String.format(
                "%s leads the prediction leaderboard with %d %s across %d scored %s (%d exact %s).",
                first.name(),
                first.points(), plural(first.points(), "point", "points"),
                first.predictionsScored(), plural(first.predictionsScored(), "prediction", "predictions"),
                first.exactHits(), plural(first.exactHits(), "hit", "hits")
        );
        return ComputedFacts.grounded(MatchStatQuery.PREDICTIONS_LEADERBOARD, facts, template);
    }

    private Map<String, Object> toLeaderMap(LeaderboardEntryResponse e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rank", e.rank());
        m.put("name", e.name());
        m.put("points", e.points());
        m.put("exactHits", e.exactHits());
        m.put("predictionsScored", e.predictionsScored());
        return m;
    }

    private ComputedFacts computeScoreSummary(Match match, ScoreboardResponse sb, int inningsFilter, List<Ball> scoped) {
        Map<String, Object> facts = new LinkedHashMap<>();
        if (inningsFilter == 1 || inningsFilter == 2) {
            int runs = scoped.stream().mapToInt(b -> b.getRunsScored() + b.getExtras()).sum();
            int wickets = (int) scoped.stream().filter(Ball::isWicket).count();
            int legalBalls = (int) scoped.stream().filter(Ball::isLegalBall).count();
            String overs = CricketMatchEngine.formatOvers(legalBalls);
            double rr = CricketMatchEngine.calculateRunRate(runs, legalBalls);
            String team = inningsFilter == 1 ? match.getTeamOne() : match.getTeamTwo();
            facts.put("innings", inningsFilter);
            facts.put("battingTeam", team);
            facts.put("runs", runs);
            facts.put("wickets", wickets);
            facts.put("overs", overs);
            facts.put("runRate", rr);
            String template = String.format("In innings %d, %s scored %d/%d in %s overs (run rate %s).",
                    inningsFilter, team, runs, wickets, overs, formatDecimal(rr));
            return ComputedFacts.grounded(MatchStatQuery.SCORE_SUMMARY, facts, template);
        }

        facts.put("battingTeam", sb.battingTeam());
        facts.put("bowlingTeam", sb.bowlingTeam());
        facts.put("innings", sb.innings());
        facts.put("runs", sb.runs());
        facts.put("wickets", sb.wickets());
        facts.put("overs", sb.overs());
        facts.put("totalOvers", sb.totalOvers());
        facts.put("runRate", sb.runRate());
        facts.put("status", sb.status());
        String template;
        if (sb.innings() == 2 && sb.target() != null && sb.runsRequired() != null && "LIVE".equals(sb.status())) {
            facts.put("target", sb.target());
            facts.put("runsRequired", sb.runsRequired());
            facts.put("ballsRemaining", sb.ballsRemaining());
            template = String.format("%s are %d/%d in %s overs (RR %s), needing %d runs off %d balls to reach %d.",
                    sb.battingTeam(), sb.runs(), sb.wickets(), sb.overs(), formatDecimal(sb.runRate()),
                    sb.runsRequired(), sb.ballsRemaining(), sb.target());
        } else if (sb.result() != null) {
            facts.put("result", sb.result());
            template = String.format("%s: %s finished on %d/%d in %s overs (RR %s).",
                    sb.result(), sb.battingTeam(), sb.runs(), sb.wickets(), sb.overs(), formatDecimal(sb.runRate()));
        } else {
            template = String.format("%s are %d/%d in %s overs (RR %s) against %s.",
                    sb.battingTeam(), sb.runs(), sb.wickets(), sb.overs(), formatDecimal(sb.runRate()), sb.bowlingTeam());
        }
        return ComputedFacts.grounded(MatchStatQuery.SCORE_SUMMARY, facts, template);
    }

    private ComputedFacts computeTopScorer(List<Ball> scoped, int inningsFilter) {
        List<BatterLine> batters = aggregateBatters(scoped);
        if (batters.isEmpty()) {
            return ComputedFacts.refusal("No batting stats are available yet.");
        }
        int maxRuns = batters.stream().mapToInt(BatterLine::runs).max().orElse(0);
        List<BatterLine> leaders = batters.stream()
                .filter(b -> b.runs() == maxRuns)
                .sorted(Comparator.comparing(BatterLine::name))
                .toList();

        Map<String, Object> facts = new LinkedHashMap<>();
        if (inningsFilter > 0) facts.put("innings", inningsFilter);
        facts.put("topScorers", leaders.stream().map(this::toBatterMap).toList());

        String scope = inningsFilter > 0 ? " in innings " + inningsFilter : "";
        String template;
        if (leaders.size() == 1) {
            BatterLine b = leaders.getFirst();
            template = String.format("%s is the top scorer%s with %d %s off %d %s (%d %s, %d %s, SR %s).",
                    b.name(), scope,
                    b.runs(), plural(b.runs(), "run", "runs"),
                    b.balls(), plural(b.balls(), "ball", "balls"),
                    b.fours(), plural(b.fours(), "four", "fours"),
                    b.sixes(), plural(b.sixes(), "six", "sixes"),
                    formatDecimal(b.strikeRate()));
        } else {
            String names = leaders.stream().map(BatterLine::name).collect(Collectors.joining(" and "));
            template = String.format("%s are tied as top scorers%s with %d %s each.",
                    names, scope, maxRuns, plural(maxRuns, "run", "runs"));
        }
        return ComputedFacts.grounded(MatchStatQuery.TOP_SCORER, facts, template);
    }

    private ComputedFacts computeTopBowler(List<Ball> scoped, int inningsFilter) {
        List<BowlerLine> bowlers = aggregateBowlers(scoped);
        if (bowlers.isEmpty()) {
            return ComputedFacts.refusal("No bowling stats are available yet.");
        }
        int maxWickets = bowlers.stream().mapToInt(BowlerLine::wickets).max().orElse(0);
        List<BowlerLine> leaders = bowlers.stream()
                .filter(b -> b.wickets() == maxWickets)
                .sorted(Comparator.comparingDouble(BowlerLine::economy).thenComparing(BowlerLine::name))
                .toList();

        Map<String, Object> facts = new LinkedHashMap<>();
        if (inningsFilter > 0) facts.put("innings", inningsFilter);
        facts.put("topBowlers", leaders.stream().map(this::toBowlerMap).toList());

        String scope = inningsFilter > 0 ? " in innings " + inningsFilter : "";
        if (maxWickets == 0) {
            return ComputedFacts.grounded(MatchStatQuery.TOP_BOWLER, facts,
                    "No wickets have fallen yet" + scope + ".");
        }
        BowlerLine best = leaders.getFirst();
        String template = String.format(
                "%s leads the bowling%s with %d %s for %d %s in %s overs (economy %s).",
                best.name(), scope,
                best.wickets(), plural(best.wickets(), "wicket", "wickets"),
                best.runsConceded(), plural(best.runsConceded(), "run", "runs"),
                CricketMatchEngine.formatOvers(best.legalBalls()), formatDecimal(best.economy())
        );
        return ComputedFacts.grounded(MatchStatQuery.TOP_BOWLER, facts, template);
    }

    private ComputedFacts computeMostBoundary(List<Ball> scoped, int boundaryRuns, int inningsFilter) {
        List<BatterLine> batters = aggregateBatters(scoped);
        int maxCount = batters.stream()
                .mapToInt(b -> boundaryRuns == 6 ? b.sixes() : b.fours())
                .max().orElse(0);
        String label = boundaryRuns == 6 ? "sixes" : "fours";
        String scope = inningsFilter > 0 ? " in innings " + inningsFilter : "";
        if (maxCount == 0) {
            Map<String, Object> facts = Map.of("count", 0);
            return ComputedFacts.grounded(
                    boundaryRuns == 6 ? MatchStatQuery.MOST_SIXES : MatchStatQuery.MOST_FOURS,
                    facts,
                    "No " + label + " have been hit yet" + scope + "."
            );
        }
        List<BatterLine> leaders = batters.stream()
                .filter(b -> (boundaryRuns == 6 ? b.sixes() : b.fours()) == maxCount)
                .sorted(Comparator.comparing(BatterLine::name))
                .toList();
        Map<String, Object> facts = new LinkedHashMap<>();
        if (inningsFilter > 0) facts.put("innings", inningsFilter);
        facts.put("maxCount", maxCount);
        facts.put("leaders", leaders.stream().map(b -> Map.of(
                "name", b.name(),
                label, maxCount,
                "runs", b.runs()
        )).toList());

        String names = leaders.stream().map(BatterLine::name).collect(Collectors.joining(" and "));
        String template = String.format("%s %s the most %s%s with %d.",
                names, leaders.size() == 1 ? "has" : "are tied for", label, scope, maxCount);
        return ComputedFacts.grounded(
                boundaryRuns == 6 ? MatchStatQuery.MOST_SIXES : MatchStatQuery.MOST_FOURS,
                facts,
                template
        );
    }

    private ComputedFacts computeCreaseFacts(ScoreboardResponse sb, List<Ball> cycleBalls) {
        List<Ball> currentInn = cycleBalls.stream().filter(b -> b.getInnings() == sb.innings()).toList();
        Map<String, BatterLine> batters = aggregateBatters(currentInn).stream()
                .collect(Collectors.toMap(BatterLine::name, b -> b));
        BatterLine striker = batters.get(sb.striker());
        BatterLine nonStriker = batters.get(sb.nonStriker());

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("striker", striker != null ? toBatterMap(striker) : Map.of("name", sb.striker()));
        facts.put("nonStriker", nonStriker != null ? toBatterMap(nonStriker) : Map.of("name", sb.nonStriker()));
        facts.put("bowler", sb.bowler());

        String strikerTxt = striker != null
                ? String.format("%s (%d off %d)", striker.name(), striker.runs(), striker.balls())
                : sb.striker();
        String nonStrikerTxt = nonStriker != null
                ? String.format("%s (%d off %d)", nonStriker.name(), nonStriker.runs(), nonStriker.balls())
                : sb.nonStriker();
        String template = String.format("At the crease: %s on strike and %s at the non-striker end. %s is bowling.",
                strikerTxt, nonStrikerTxt, sb.bowler());
        return ComputedFacts.grounded(MatchStatQuery.PARTNERSHIP_AND_CREASE, facts, template);
    }

    private ComputedFacts computeBoundariesSummary(List<Ball> scoped, int inningsFilter) {
        int fours = (int) scoped.stream().filter(b -> b.getRunsScored() == 4).count();
        int sixes = (int) scoped.stream().filter(b -> b.getRunsScored() == 6).count();
        int boundaryRuns = fours * 4 + sixes * 6;
        int dots = (int) scoped.stream().filter(b -> b.isLegalBall() && b.getRunsScored() == 0 && b.getExtras() == 0).count();

        Map<String, Object> facts = new LinkedHashMap<>();
        if (inningsFilter > 0) facts.put("innings", inningsFilter);
        facts.put("fours", fours);
        facts.put("sixes", sixes);
        facts.put("boundaryRuns", boundaryRuns);
        facts.put("dotBalls", dots);

        String scope = inningsFilter > 0 ? " in innings " + inningsFilter : "";
        String template = String.format("There have been %d %s and %d %s (%d boundary %s) plus %d dot %s%s.",
                fours, plural(fours, "four", "fours"),
                sixes, plural(sixes, "six", "sixes"),
                boundaryRuns, plural(boundaryRuns, "run", "runs"),
                dots, plural(dots, "ball", "balls"), scope);
        return ComputedFacts.grounded(MatchStatQuery.BOUNDARIES_SUMMARY, facts, template);
    }

    private ComputedFacts computeExtrasBreakdown(List<Ball> scoped, int inningsFilter) {
        int total = 0;
        int wides = 0;
        int noBalls = 0;
        int byes = 0;
        int legByes = 0;
        for (Ball b : scoped) {
            int e = b.getExtras();
            total += e;
            if ("WIDE".equals(b.getExtraType())) wides += e;
            else if ("NO_BALL".equals(b.getExtraType())) noBalls += e;
            else if ("BYE".equals(b.getExtraType())) byes += e;
            else if ("LEG_BYE".equals(b.getExtraType())) legByes += e;
        }
        Map<String, Object> facts = new LinkedHashMap<>();
        if (inningsFilter > 0) facts.put("innings", inningsFilter);
        facts.put("totalExtras", total);
        facts.put("wides", wides);
        facts.put("noBalls", noBalls);
        facts.put("byes", byes);
        facts.put("legByes", legByes);

        String scope = inningsFilter > 0 ? " in innings " + inningsFilter : "";
        String template = String.format("Total extras%s: %d (%d %s, %d %s, %d %s, %d %s).",
                scope, total,
                wides, plural(wides, "wide", "wides"),
                noBalls, plural(noBalls, "no-ball", "no-balls"),
                byes, plural(byes, "bye", "byes"),
                legByes, plural(legByes, "leg-bye", "leg-byes"));
        return ComputedFacts.grounded(MatchStatQuery.EXTRAS_BREAKDOWN, facts, template);
    }

    private ComputedFacts computeBestOver(List<Ball> scoped, int inningsFilter) {
        List<OverLine> overs = aggregateOvers(scoped);
        OverLine best = overs.stream()
                .max(Comparator.comparingInt(OverLine::runs)
                        .thenComparing(Comparator.comparingInt(OverLine::overNo).reversed()))
                .orElse(null);
        if (best == null) {
            return ComputedFacts.refusal("No overs have been bowled yet.");
        }
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("innings", best.innings());
        facts.put("overNumber", best.overNo() + 1);
        facts.put("runs", best.runs());
        facts.put("wickets", best.wickets());
        String template = String.format("The highest-scoring over%s is innings %d, over %d with %d %s (%d %s).",
                inningsFilter > 0 ? " in innings " + inningsFilter : "",
                best.innings(), best.overNo() + 1,
                best.runs(), plural(best.runs(), "run", "runs"),
                best.wickets(), plural(best.wickets(), "wicket", "wickets"));
        return ComputedFacts.grounded(MatchStatQuery.BEST_OVER, facts, template);
    }

    private ComputedFacts computeRecentBalls(List<Ball> cycleBalls) {
        int start = Math.max(0, cycleBalls.size() - 6);
        List<Ball> recent = cycleBalls.subList(start, cycleBalls.size());
        int totalRuns = recent.stream().mapToInt(b -> b.getRunsScored() + b.getExtras()).sum();
        int wickets = (int) recent.stream().filter(Ball::isWicket).count();
        String sequence = recent.stream().map(MatchStatsService::ballToken).collect(Collectors.joining(", "));

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("ballCount", recent.size());
        facts.put("runs", totalRuns);
        facts.put("wickets", wickets);
        facts.put("sequence", sequence);

        String template = String.format("Last %d %s: %s (%d %s, %d %s).",
                recent.size(), plural(recent.size(), "ball", "balls"), sequence,
                totalRuns, plural(totalRuns, "run", "runs"),
                wickets, plural(wickets, "wicket", "wickets"));
        return ComputedFacts.grounded(MatchStatQuery.RECENT_BALLS, facts, template);
    }

    private ComputedFacts computeWicketsList(List<Ball> scoped, int inningsFilter) {
        List<Ball> wickets = scoped.stream().filter(Ball::isWicket).toList();
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("wicketCount", wickets.size());
        String scope = inningsFilter > 0 ? " in innings " + inningsFilter : "";
        if (wickets.isEmpty()) {
            return ComputedFacts.grounded(MatchStatQuery.WICKETS_LIST, facts,
                    "No wickets have fallen yet" + scope + ".");
        }
        List<Map<String, Object>> list = wickets.stream().map(b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("dismissed", b.getDismissedPlayer() != null ? b.getDismissedPlayer() : b.getBatsman());
            m.put("wicketType", b.getWicketType() != null ? b.getWicketType() : "WICKET");
            m.put("bowler", b.getBowler());
            m.put("overDisplay", b.getOverNo() + "." + b.getBallInOver());
            return m;
        }).toList();
        facts.put("wickets", list);

        String joined = wickets.stream()
                .limit(5)
                .map(b -> (b.getDismissedPlayer() != null ? b.getDismissedPlayer() : b.getBatsman())
                        + " (" + (b.getWicketType() != null ? b.getWicketType() : "OUT")
                        + ", " + b.getOverNo() + "." + b.getBallInOver() + ")")
                .collect(Collectors.joining("; "));
        String template = String.format("%d %s%s: %s%s.",
                wickets.size(), plural(wickets.size(), "wicket", "wickets"), scope, joined,
                wickets.size() > 5 ? " (showing latest entries)" : "");
        return ComputedFacts.grounded(MatchStatQuery.WICKETS_LIST, facts, template);
    }

    private ComputedFacts computeRunRateAndChase(ScoreboardResponse sb) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("runRate", sb.runRate());
        facts.put("runs", sb.runs());
        facts.put("wickets", sb.wickets());
        facts.put("overs", sb.overs());
        facts.put("ballsRemaining", sb.ballsRemaining());

        String template;
        if (sb.innings() == 2 && sb.target() != null && sb.runsRequired() != null) {
            facts.put("target", sb.target());
            facts.put("runsRequired", sb.runsRequired());
            if (sb.requiredRunRate() != null) {
                facts.put("requiredRunRate", sb.requiredRunRate());
                template = String.format("%s need %d runs off %d balls to reach %d. Current RR is %s, required RR is %s.",
                        sb.battingTeam(), sb.runsRequired(), sb.ballsRemaining(), sb.target(),
                        formatDecimal(sb.runRate()), formatDecimal(sb.requiredRunRate()));
            } else {
                template = String.format("%s are on %d/%d in %s overs (RR %s) chasing %d.",
                        sb.battingTeam(), sb.runs(), sb.wickets(), sb.overs(), formatDecimal(sb.runRate()), sb.target());
            }
        } else {
            template = String.format("%s are scoring at a run rate of %s (%d/%d in %s overs) with %d balls remaining.",
                    sb.battingTeam(), formatDecimal(sb.runRate()), sb.runs(), sb.wickets(), sb.overs(), sb.ballsRemaining());
        }
        return ComputedFacts.grounded(MatchStatQuery.RUN_RATE_AND_CHASE, facts, template);
    }

    private ComputedFacts computePlayerStats(List<Ball> scoped, String playerName, int inningsFilter) {
        if (playerName == null || playerName.isBlank()) {
            return ComputedFacts.refusal("I couldn't identify that player in this match's data.");
        }
        BatterLine batting = aggregateBatters(scoped).stream()
                .filter(b -> b.name().equalsIgnoreCase(playerName))
                .findFirst().orElse(null);
        BowlerLine bowling = aggregateBowlers(scoped).stream()
                .filter(b -> b.name().equalsIgnoreCase(playerName))
                .findFirst().orElse(null);

        if (batting == null && bowling == null) {
            return ComputedFacts.refusal("No stats found for " + playerName + " in the current match cycle.");
        }

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("player", playerName);
        if (inningsFilter > 0) facts.put("innings", inningsFilter);
        List<String> parts = new ArrayList<>();
        if (batting != null) {
            facts.put("batting", toBatterMap(batting));
            parts.add(String.format("batted for %d %s off %d %s (%d %s, %d %s, SR %s)",
                    batting.runs(), plural(batting.runs(), "run", "runs"),
                    batting.balls(), plural(batting.balls(), "ball", "balls"),
                    batting.fours(), plural(batting.fours(), "four", "fours"),
                    batting.sixes(), plural(batting.sixes(), "six", "sixes"),
                    formatDecimal(batting.strikeRate())));
        }
        if (bowling != null) {
            facts.put("bowling", toBowlerMap(bowling));
            parts.add(String.format("bowled %s overs, conceding %d %s for %d %s (economy %s)",
                    CricketMatchEngine.formatOvers(bowling.legalBalls()),
                    bowling.runsConceded(), plural(bowling.runsConceded(), "run", "runs"),
                    bowling.wickets(), plural(bowling.wickets(), "wicket", "wickets"),
                    formatDecimal(bowling.economy())));
        }
        String template = playerName + " has " + String.join(" and ", parts) + ".";
        return ComputedFacts.grounded(MatchStatQuery.PLAYER_STATS, facts, template);
    }

    private ComputedFacts computeInningsComparison(ScoreboardResponse sb) {
        Map<String, Object> facts = new LinkedHashMap<>();
        if (sb.firstInnings() == null) {
            facts.put("battingTeam", sb.battingTeam());
            facts.put("runs", sb.runs());
            facts.put("wickets", sb.wickets());
            facts.put("overs", sb.overs());
            return ComputedFacts.grounded(MatchStatQuery.INNINGS_COMPARISON, facts,
                    String.format("Only innings 1 is underway: %s are %d/%d in %s overs.",
                            sb.battingTeam(), sb.runs(), sb.wickets(), sb.overs()));
        }

        var first = sb.firstInnings();
        facts.put("firstInnings", Map.of(
                "team", first.battingTeam(),
                "runs", first.runs(),
                "wickets", first.wickets(),
                "overs", first.overs(),
                "runRate", first.runRate()
        ));

        if (sb.secondInnings() != null) {
            var second = sb.secondInnings();
            facts.put("secondInnings", Map.of(
                    "team", second.battingTeam(),
                    "runs", second.runs(),
                    "wickets", second.wickets(),
                    "overs", second.overs(),
                    "runRate", second.runRate()
            ));
            if (sb.result() != null) {
                facts.put("result", sb.result());
            }
            String template = String.format("1st innings: %s %d/%d (%s ov, RR %s). 2nd innings: %s %d/%d (%s ov, RR %s)%s.",
                    first.battingTeam(), first.runs(), first.wickets(), first.overs(), formatDecimal(first.runRate()),
                    second.battingTeam(), second.runs(), second.wickets(), second.overs(), formatDecimal(second.runRate()),
                    sb.result() != null ? ". " + sb.result() : "");
            return ComputedFacts.grounded(MatchStatQuery.INNINGS_COMPARISON, facts, template);
        }

        facts.put("secondInningsRuns", sb.runs());
        facts.put("secondInningsWickets", sb.wickets());
        facts.put("secondInningsOvers", sb.overs());
        facts.put("secondInningsTeam", sb.battingTeam());
        String template = String.format("1st innings: %s %d/%d (%s ov, RR %s). Currently in 2nd innings: %s %d/%d (%s ov).",
                first.battingTeam(), first.runs(), first.wickets(), first.overs(), formatDecimal(first.runRate()),
                sb.battingTeam(), sb.runs(), sb.wickets(), sb.overs());
        return ComputedFacts.grounded(MatchStatQuery.INNINGS_COMPARISON, facts, template);
    }

    private Map<String, Object> toBatterMap(BatterLine b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", b.name());
        m.put("runs", b.runs());
        m.put("balls", b.balls());
        m.put("fours", b.fours());
        m.put("sixes", b.sixes());
        m.put("strikeRate", b.strikeRate());
        return m;
    }

    private Map<String, Object> toBowlerMap(BowlerLine b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", b.name());
        m.put("wickets", b.wickets());
        m.put("runsConceded", b.runsConceded());
        m.put("overs", CricketMatchEngine.formatOvers(b.legalBalls()));
        m.put("economy", b.economy());
        return m;
    }

    static List<BatterLine> aggregateBatters(List<Ball> balls) {
        Map<String, int[]> stats = new LinkedHashMap<>(); // [runs, balls, fours, sixes]
        for (Ball b : balls) {
            String batter = b.getBatsman();
            if (batter == null || batter.isBlank()) continue;
            int[] arr = stats.computeIfAbsent(batter, k -> new int[4]);
            arr[0] += b.getRunsScored();
            if (!"WIDE".equals(b.getExtraType())) {
                arr[1] += 1;
            }
            if (b.getRunsScored() == 4) arr[2] += 1;
            if (b.getRunsScored() == 6) arr[3] += 1;
        }
        return stats.entrySet().stream()
                .map(e -> {
                    int[] s = e.getValue();
                    double sr = s[1] > 0
                            ? BigDecimal.valueOf(s[0]).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(s[1]), 2, RoundingMode.HALF_UP).doubleValue()
                            : 0.0;
                    return new BatterLine(e.getKey(), s[0], s[1], s[2], s[3], sr);
                })
                .toList();
    }

    static List<BowlerLine> aggregateBowlers(List<Ball> balls) {
        Map<String, int[]> stats = new LinkedHashMap<>(); // [wickets, runsConceded, legalBalls]
        for (Ball b : balls) {
            String bowler = b.getBowler();
            if (bowler == null || bowler.isBlank()) continue;
            int[] arr = stats.computeIfAbsent(bowler, k -> new int[3]);
            // Run outs are not credited to the bowler in cricket.
            if (b.isWicket() && !"RUN_OUT".equals(b.getWicketType())) {
                arr[0] += 1;
            }
            // Byes and leg-byes are not charged against the bowler.
            if (!"BYE".equals(b.getExtraType()) && !"LEG_BYE".equals(b.getExtraType())) {
                arr[1] += b.getRunsScored() + b.getExtras();
            }
            if (b.isLegalBall()) {
                arr[2] += 1;
            }
        }
        return stats.entrySet().stream()
                .map(e -> {
                    int[] s = e.getValue();
                    double econ = CricketMatchEngine.calculateRunRate(s[1], s[2]);
                    return new BowlerLine(e.getKey(), s[0], s[1], s[2], econ);
                })
                .toList();
    }

    static List<OverLine> aggregateOvers(List<Ball> balls) {
        Map<String, int[]> stats = new LinkedHashMap<>(); // [innings, overNo, runs, wickets]
        for (Ball b : balls) {
            String key = b.getInnings() + ":" + b.getOverNo();
            int[] arr = stats.computeIfAbsent(key, k -> new int[]{b.getInnings(), b.getOverNo(), 0, 0});
            arr[2] += b.getRunsScored() + b.getExtras();
            if (b.isWicket()) arr[3] += 1;
        }
        return stats.values().stream()
                .map(a -> new OverLine(a[0], a[1], a[2], a[3]))
                .toList();
    }

    private static String ballToken(Ball b) {
        if (b.isWicket()) return "W";
        if ("WIDE".equals(b.getExtraType())) return b.getExtras() + "wd";
        if ("NO_BALL".equals(b.getExtraType())) return (b.getRunsScored() > 0 ? b.getRunsScored() + "+" : "") + "nb";
        if ("BYE".equals(b.getExtraType())) return b.getExtras() + "b";
        if ("LEG_BYE".equals(b.getExtraType())) return b.getExtras() + "lb";
        return String.valueOf(b.getRunsScored());
    }

    private static String plural(long count, String singular, String plural) {
        return count == 1 ? singular : plural;
    }

    private static String formatDecimal(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    record BatterLine(String name, int runs, int balls, int fours, int sixes, double strikeRate) {
    }

    record BowlerLine(String name, int wickets, int runsConceded, int legalBalls, double economy) {
    }

    record OverLine(int innings, int overNo, int runs, int wickets) {
    }

    public record ComputedFacts(
            MatchStatQuery intent,
            Map<String, Object> factsMap,
            Set<BigDecimal> allowedNumbers,
            String templateAnswer,
            boolean isRefusal
    ) {
        static ComputedFacts grounded(MatchStatQuery intent, Map<String, Object> factsMap, String templateAnswer) {
            Set<BigDecimal> allowed = NumberGrounder.collectAllowedNumbers(factsMap);
            return new ComputedFacts(intent, factsMap, allowed, templateAnswer, false);
        }

        static ComputedFacts refusal(String message) {
            return new ComputedFacts(MatchStatQuery.UNSUPPORTED, Map.of(), Set.of(), message, true);
        }
    }

    public record InningsComputedFacts(
            String battingTeam,
            String bowlingTeam,
            int runs,
            int wickets,
            String overs,
            Map<String, Object> factsMap,
            Set<BigDecimal> allowedNumbers,
            String templateSummary,
            List<String> templateHighlights
    ) {
    }
}
