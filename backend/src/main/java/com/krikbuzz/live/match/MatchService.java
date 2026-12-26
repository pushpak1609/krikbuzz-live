package com.krikbuzz.live.match;

import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchDtos.BallsResponse;
import com.krikbuzz.live.match.MatchDtos.MatchSummaryResponse;
import com.krikbuzz.live.match.MatchDtos.MatchesResponse;
import com.krikbuzz.live.match.MatchDtos.ScoreboardResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class MatchService {

    private final MatchRepository matchRepository;
    private final BallRepository ballRepository;

    public MatchService(MatchRepository matchRepository, BallRepository ballRepository) {
        this.matchRepository = matchRepository;
        this.ballRepository = ballRepository;
    }

    @Transactional(readOnly = true)
    public MatchesResponse getMatches() {
        List<MatchSummaryResponse> summaries = matchRepository.findAllByOrderByIdAsc().stream()
                .map(this::toSummary)
                .toList();
        return new MatchesResponse(summaries);
    }

    @Transactional(readOnly = true)
    public BallsResponse getBallsSince(String matchId, int since) {
        if (since < 0) {
            throw new IllegalArgumentException("since must be >= 0");
        }
        if (!matchRepository.existsById(matchId)) {
            throw new MatchNotFoundException(matchId);
        }
        List<BallResponse> balls = ballRepository.findByMatchIdAndSeqGreaterThanOrderBySeqAsc(matchId, since)
                .stream()
                .map(BallResponse::from)
                .toList();
        return new BallsResponse(balls);
    }

    @Transactional(readOnly = true)
    public int getLatestSeq(String matchId) {
        return ballRepository.findMaxSeqByMatchId(matchId);
    }

    private MatchSummaryResponse toSummary(Match match) {
        List<Ball> cycleBalls = ballRepository.findByMatchIdAndCycleOrderBySeqAsc(
                match.getId(),
                match.getCurrentCycle()
        );
        CricketMatchEngine engine = CricketMatchEngine.replay(
                match.getTeamOne(),
                match.getTeamTwo(),
                match.getTotalOvers(),
                match.getCurrentCycle(),
                cycleBalls
        );
        int lastSeq = Math.max(match.getLastSeq(), ballRepository.findMaxSeqByMatchId(match.getId()));
        ScoreboardResponse scoreboard = engine.toScoreboard(lastSeq);
        return new MatchSummaryResponse(
                match.getId(),
                match.getTeamOne(),
                match.getTeamTwo(),
                match.getTotalOvers(),
                match.getCurrentCycle(),
                lastSeq,
                scoreboard
        );
    }
}
