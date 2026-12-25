package com.krikbuzz.live.ai;

import com.krikbuzz.live.match.MatchDtos.BallResponse;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rejects AI commentary lines that contain likely misspellings of the ball's player names
 * (for example, "Siddhharth" instead of "Siddharth" or "Shrama" instead of "Sharma").
 */
public final class PlayerNameGrounder {

    private static final Pattern WORD_PATTERN = Pattern.compile("[\\p{L}]+(?:'s|’s)?");
    private static final Pattern POSSESSIVE_SUFFIX = Pattern.compile("(?:'s|’s)$", Pattern.CASE_INSENSITIVE);

    // Common English and cricket words excluded from fuzzy name-typo matching to prevent false positives.
    private static final Set<String> COMMON_WORDS = Set.of(
            "what", "that", "beat", "beats", "bats", "chat", "will", "till", "fill", "hill", "kill", "mill", "bill",
            "well", "went", "were", "with", "this", "then", "them", "they", "near", "fair", "hair", "pair",
            "main", "mean", "lean", "been", "seen", "keen", "even", "ever", "over", "down", "back", "ball",
            "line", "long", "wide", "side", "fine", "fast", "four", "from", "deep", "edge", "shot", "pace",
            "spin", "gone", "high", "huge", "runs", "take", "just", "into", "onto", "left", "more", "next",
            "nice", "only", "once", "open", "past", "pull", "push", "safe", "save", "sent", "slip", "slow",
            "spot", "stop", "sure", "time", "turn", "when", "zone", "green", "swing", "sing", "sings", "ready",
            "plate", "panel", "finish", "clean", "first", "fierce", "tier", "pier", "fire", "here", "rare",
            "rain", "pain", "gain", "year", "dear", "fear", "gear", "hear", "rear", "tear", "wear", "bails",
            "bills", "fills", "hills", "kills", "mills", "pills", "tills", "wills", "sills", "good", "goes",
            "grab", "hard", "hold", "home", "keep", "late", "lead", "look", "made", "make", "mark", "miss",
            "move", "much", "must", "need", "play", "pure", "read", "real", "rest", "role", "room", "same",
            "seem", "send", "show", "sign", "some", "soon", "such", "tell", "than", "thus", "tied", "took",
            "true", "very", "wait", "walk", "wall", "want", "warm", "wind", "wing", "work", "wrap", "zero",
            "dead", "deaf", "deal", "does", "done", "door", "draw", "drop", "ease", "eyes", "face",
            "fact", "fall", "feet", "felt", "flat", "flow", "full", "game", "gift", "half", "hand", "head",
            "heat", "held", "help", "hits", "hook", "hope", "kept", "kick", "kind", "know", "land", "last",
            "legs", "lift", "live", "loft", "loop", "lose", "loss", "lost", "luck", "many", "meet", "mild",
            "mind", "name", "neat", "note", "pack", "pads", "part", "pass", "path", "pick", "plan", "plus",
            "post", "race", "rank", "rate", "ride", "ring", "rise", "risk", "road", "roar", "rock", "roll",
            "rope", "rule", "rush", "sale", "seam", "seat", "seek", "self", "sell", "silk", "size",
            "skid", "skip", "slap", "snap", "soar", "soft", "sold", "sole", "song", "sort", "star", "stay",
            "step", "stir", "suit", "tail", "talk", "tall", "team", "tend", "term", "test", "text", "thin",
            "tide", "tilt", "tiny", "tips", "told", "tone", "toss", "trap", "trim", "trip", "type", "upon",
            "used", "vast", "view", "weak", "week", "whom", "wild", "wise", "wish", "word", "yard", "yell"
    );

    private PlayerNameGrounder() {
    }

    public static boolean hasMisspelledPlayerName(String commentary, BallResponse ball) {
        if (ball == null) {
            return false;
        }
        Set<String> players = new LinkedHashSet<>();
        addIfPresent(players, ball.batter());
        addIfPresent(players, ball.nonStriker());
        addIfPresent(players, ball.bowler());
        addIfPresent(players, ball.dismissedPlayer());
        return hasMisspelledPlayerName(commentary, players);
    }

    public static boolean hasMisspelledPlayerName(String commentary, Set<String> playerNames) {
        if (commentary == null || commentary.isBlank() || playerNames == null || playerNames.isEmpty()) {
            return false;
        }

        Set<String> validNameTokens = extractNameTokens(playerNames);
        if (validNameTokens.isEmpty()) {
            return false;
        }

        Matcher matcher = WORD_PATTERN.matcher(commentary);
        while (matcher.find()) {
            String rawToken = POSSESSIVE_SUFFIX.matcher(matcher.group()).replaceAll("");
            if (rawToken.length() < 3) {
                continue;
            }
            String tokenLower = rawToken.toLowerCase(Locale.ROOT);
            if (validNameTokens.contains(tokenLower) || COMMON_WORDS.contains(tokenLower)) {
                continue;
            }

            boolean capitalized = Character.isUpperCase(rawToken.charAt(0));
            String tokenCollapsed = collapseRepeats(tokenLower);

            for (String nameLower : validNameTokens) {
                if (nameLower.length() < 3) {
                    continue;
                }
                if (isLikelyMisspelling(tokenLower, tokenCollapsed, capitalized, nameLower)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isLikelyMisspelling(
            String tokenLower,
            String tokenCollapsed,
            boolean capitalized,
            String nameLower
    ) {
        int nameLen = nameLower.length();

        // Catch doubled/dropped repeated letters like "Siddhharth" or "Rohann" (or "Raoo" when capitalized).
        if (tokenCollapsed.equals(collapseRepeats(nameLower)) && (nameLen >= 4 || capitalized)) {
            return true;
        }

        if (nameLen < 4 || Math.abs(tokenLower.length() - nameLen) > 2) {
            return false;
        }

        int distance = damerauLevenshtein(tokenLower, nameLower);
        if (nameLen >= 7) {
            return distance <= 2;
        }
        if (nameLen >= 5) {
            return distance == 1;
        }
        return capitalized && distance == 1;
    }

    private static Set<String> extractNameTokens(Set<String> playerNames) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String name : playerNames) {
            if (name == null || name.isBlank()) {
                continue;
            }
            Matcher matcher = WORD_PATTERN.matcher(name);
            while (matcher.find()) {
                String token = POSSESSIVE_SUFFIX.matcher(matcher.group()).replaceAll("");
                if (!token.isBlank()) {
                    tokens.add(token.toLowerCase(Locale.ROOT));
                }
            }
        }
        return tokens;
    }

    private static void addIfPresent(Set<String> target, String value) {
        if (value != null && !value.isBlank()) {
            target.add(value);
        }
    }

    private static String collapseRepeats(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        char prev = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (i == 0 || ch != prev) {
                sb.append(ch);
                prev = ch;
            }
        }
        return sb.toString();
    }

    /**
     * Optimal string alignment (restricted Damerau-Levenshtein) distance where single-character
     * insertion, deletion, substitution, and adjacent transposition each cost 1.
     */
    static int damerauLevenshtein(String a, String b) {
        int m = a.length();
        int n = b.length();
        int[][] dp = new int[m + 1][n + 1];
        for (int i = 0; i <= m; i++) {
            dp[i][0] = i;
        }
        for (int j = 0; j <= n; j++) {
            dp[0][j] = j;
        }
        for (int i = 1; i <= m; i++) {
            for (int j = 1; j <= n; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int val = Math.min(
                        Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                        dp[i - 1][j - 1] + cost
                );
                if (i > 1 && j > 1
                        && a.charAt(i - 1) == b.charAt(j - 2)
                        && a.charAt(i - 2) == b.charAt(j - 1)) {
                    val = Math.min(val, dp[i - 2][j - 2] + 1);
                }
                dp[i][j] = val;
            }
        }
        return dp[m][n];
    }
}
