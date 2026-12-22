package com.krikbuzz.live.match;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/matches")
public class MatchController {

    @PostMapping("/{id}/simulate")
    public SimulateResponse simulate(@PathVariable String id) {
        return new SimulateResponse("accepted", id, "Simulation endpoint placeholder (ADMIN only)");
    }

    public record SimulateResponse(String status, String matchId, String message) {
    }
}
