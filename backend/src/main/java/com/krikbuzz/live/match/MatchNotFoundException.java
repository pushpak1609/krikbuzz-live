package com.krikbuzz.live.match;

public class MatchNotFoundException extends RuntimeException {

    public MatchNotFoundException(String matchId) {
        super("Match not found: " + matchId);
    }
}
