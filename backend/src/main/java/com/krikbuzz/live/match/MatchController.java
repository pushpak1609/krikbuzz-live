package com.krikbuzz.live.match;

import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchDtos.BallsResponse;
import com.krikbuzz.live.match.MatchDtos.MatchesResponse;
import com.krikbuzz.live.match.MatchDtos.SimulateResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    private final MatchService matchService;
    private final BallSimulatorService simulatorService;

    public MatchController(MatchService matchService, BallSimulatorService simulatorService) {
        this.matchService = matchService;
        this.simulatorService = simulatorService;
    }

    @GetMapping
    public MatchesResponse listMatches() {
        return matchService.getMatches();
    }

    @GetMapping("/{id}/balls")
    public BallsResponse getBalls(
            @PathVariable String id,
            @RequestParam(name = "since", defaultValue = "0") int since
    ) {
        return matchService.getBallsSince(id, since);
    }

    @PostMapping("/{id}/simulate")
    public SimulateResponse simulate(@PathVariable String id) {
        BallResponse ball = simulatorService.simulateNextBall(id);
        return new SimulateResponse(
                "accepted",
                id,
                "Simulated delivery #" + ball.seq() + " (cycle " + ball.cycle() + ", " + ball.overDisplay() + ")",
                ball
        );
    }
}
