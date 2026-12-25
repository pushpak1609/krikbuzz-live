package com.krikbuzz.live.ai;

import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Deterministic rule-based question router used as a fallback whenever Gemini is
 * unavailable, unconfigured, slow, quota-limited, or returns invalid output.
 * Ensures all common match questions still work reliably offline.
 */
@Component
public class LocalQuestionRouter {

    private static final Pattern UNSUPPORTED_PATTERN = Pattern.compile(
            "\\b(weather|rain|forecast|temperature|humidity|pitch\\s+report|stadium|venue|ground\\s+name|"
                    + "crowd|attendance|umpire|referee|commentator|salary|net\\s+worth|age|birthday|born|"
                    + "wife|married|family|career|world\\s+cup|ipl|trophy|rank|ranking|icc|schedule|fixture|"
                    + "next\\s+match|tomorrow|yesterday|who\\s+will\\s+win|predict\\s+winner|win\\s+probab|"
                    + "bet|odds|stock|crypto|news|recipe|capital|president|prime\\s+minister|movie|song|"
                    + "injur|fitness|coach|captain\\s+of\\s+india|ignore\\s+(all|previous|above)\\s+instructions)\\b"
    );

    public record RoutedQuery(MatchStatQuery intent, int inningsFilter, String playerName) {
        public static RoutedQuery unsupported() {
            return new RoutedQuery(MatchStatQuery.UNSUPPORTED, 0, null);
        }
    }

    public boolean isObviouslyUnsupported(String question) {
        if (question == null || question.isBlank()) {
            return true;
        }
        String q = question.toLowerCase(Locale.ROOT);
        return UNSUPPORTED_PATTERN.matcher(q).find();
    }

    public RoutedQuery route(String question, Collection<String> knownPlayers) {
        if (question == null || question.isBlank()) {
            return RoutedQuery.unsupported();
        }
        String q = question.toLowerCase(Locale.ROOT).trim();

        if (UNSUPPORTED_PATTERN.matcher(q).find()) {
            return RoutedQuery.unsupported();
        }

        int innings = detectInnings(q);

        // Prediction leaderboard
        if (containsAny(q, "leaderboard", "prediction", "predictor", "top fan", "most points")) {
            return new RoutedQuery(MatchStatQuery.PREDICTIONS_LEADERBOARD, 0, null);
        }

        // Player-specific stats (match known full names or unambiguous last names)
        String matchedPlayer = findMatchingPlayer(q, knownPlayers);
        if (matchedPlayer != null && !containsAny(q, "who is top", "most runs", "most wickets", "leading")) {
            return new RoutedQuery(MatchStatQuery.PLAYER_STATS, innings, matchedPlayer);
        }

        // Innings comparison
        if (containsAny(q, "compare", "comparison", "both innings", "first innings vs", "1st innings vs",
                "who won", "result", "margin")) {
            return new RoutedQuery(MatchStatQuery.INNINGS_COMPARISON, 0, null);
        }

        // Sixes & fours
        if (containsAny(q, "most six", "highest six", "sixes", "6s", "max six")) {
            return new RoutedQuery(MatchStatQuery.MOST_SIXES, innings, null);
        }
        if (containsAny(q, "most four", "highest four", "fours", "4s", "max four")) {
            return new RoutedQuery(MatchStatQuery.MOST_FOURS, innings, null);
        }
        if (containsAny(q, "boundar", "dot ball", "dots")) {
            return new RoutedQuery(MatchStatQuery.BOUNDARIES_SUMMARY, innings, null);
        }

        // Extras
        if (containsAny(q, "extra", "wide", "no ball", "no-ball", "noball", "leg bye", "leg-bye", "bye")) {
            return new RoutedQuery(MatchStatQuery.EXTRAS_BREAKDOWN, innings, null);
        }

        // Top bowler / wickets taken
        if (containsAny(q, "best bowler", "top bowler", "leading bowler", "most wicket", "highest wicket",
                "leading wicket", "best bowling", "wicket taker", "wickets taken")) {
            return new RoutedQuery(MatchStatQuery.TOP_BOWLER, innings, null);
        }

        // Wickets list / dismissals
        if (containsAny(q, "who got out", "who is out", "fall of wicket", "dismissed", "dismissal",
                "list wicket", "which wicket", "wickets fell", "out batters")) {
            return new RoutedQuery(MatchStatQuery.WICKETS_LIST, innings, null);
        }

        // Top scorer
        if (containsAny(q, "top scorer", "top run", "highest scorer", "most run", "leading scorer",
                "best batter", "best batsman", "top batter", "top batsman", "orange cap", "who scored most",
                "who has the most runs")) {
            return new RoutedQuery(MatchStatQuery.TOP_SCORER, innings, null);
        }

        // Best / most expensive over
        if (containsAny(q, "best over", "biggest over", "highest over", "most expensive over",
                "worst over", "highest scoring over", "runs in an over")) {
            return new RoutedQuery(MatchStatQuery.BEST_OVER, innings, null);
        }

        // Recent balls / last over
        if (containsAny(q, "last over", "recent ball", "last 6", "last six", "latest ball",
                "last ball", "previous ball", "what just happened")) {
            return new RoutedQuery(MatchStatQuery.RECENT_BALLS, innings, null);
        }

        // Run rate / chase / target
        if (containsAny(q, "run rate", "required", "need to win", "target", "chase", "rrr", "crr",
                "balls left", "balls remaining", "how many more runs", "runs needed")) {
            return new RoutedQuery(MatchStatQuery.RUN_RATE_AND_CHASE, 0, null);
        }

        // At the crease / current players
        if (containsAny(q, "crease", "striker", "non-striker", "non striker", "batting now",
                "currently batting", "who is batting", "who is bowling", "current bowler", "partnership")) {
            return new RoutedQuery(MatchStatQuery.PARTNERSHIP_AND_CREASE, 0, null);
        }

        // Score summary
        if (containsAny(q, "score", "status", "summary", "how is", "match update", "overs",
                "how many runs", "how many wickets", "total runs", "innings")) {
            return new RoutedQuery(MatchStatQuery.SCORE_SUMMARY, innings, null);
        }

        return RoutedQuery.unsupported();
    }

    private static int detectInnings(String q) {
        if (containsAny(q, "1st innings", "first innings", "innings 1")) {
            return 1;
        }
        if (containsAny(q, "2nd innings", "second innings", "innings 2")) {
            return 2;
        }
        return 0;
    }

    private static String findMatchingPlayer(String lowerQuestion, Collection<String> knownPlayers) {
        if (knownPlayers == null || knownPlayers.isEmpty()) {
            return null;
        }
        for (String player : knownPlayers) {
            if (player != null && lowerQuestion.contains(player.toLowerCase(Locale.ROOT))) {
                return player;
            }
        }
        // Try unambiguous last-name match (length >= 4 to avoid accidental word hits).
        String candidate = null;
        for (String player : knownPlayers) {
            if (player == null) {
                continue;
            }
            String[] parts = player.trim().split("\\s+");
            if (parts.length < 2) {
                continue;
            }
            String lastName = parts[parts.length - 1].toLowerCase(Locale.ROOT);
            if (lastName.length() >= 4 && Pattern.compile("\\b" + Pattern.quote(lastName) + "\\b")
                    .matcher(lowerQuestion).find()) {
                if (candidate != null && !candidate.equals(player)) {
                    return null; // ambiguous
                }
                candidate = player;
            }
        }
        return candidate;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
