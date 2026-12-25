package com.krikbuzz.live.ai;

/**
 * Explicit allowlist of database-backed statistical queries.
 * Gemini may only choose one of these intents — it never writes SQL or accesses the DB.
 */
public enum MatchStatQuery {
    SCORE_SUMMARY,
    TOP_SCORER,
    TOP_BOWLER,
    MOST_SIXES,
    MOST_FOURS,
    PARTNERSHIP_AND_CREASE,
    BOUNDARIES_SUMMARY,
    EXTRAS_BREAKDOWN,
    BEST_OVER,
    RECENT_BALLS,
    WICKETS_LIST,
    RUN_RATE_AND_CHASE,
    PLAYER_STATS,
    INNINGS_COMPARISON,
    PREDICTIONS_LEADERBOARD,
    UNSUPPORTED
}
