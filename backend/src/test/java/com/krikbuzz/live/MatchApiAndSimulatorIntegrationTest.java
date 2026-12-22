package com.krikbuzz.live;

import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.BallSimulatorService;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MatchApiAndSimulatorIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private BallSimulatorService simulatorService;

    @BeforeEach
    void resetMatches() {
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        matchRepository.save(new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 20));
    }

    @Test
    void matchesAndBallsEndpointsArePublicAndSupportSinceOrdering() throws Exception {
        // Initially empty ball list
        mockMvc.perform(get("/api/matches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches[0].id").value("demo"))
                .andExpect(jsonPath("$.matches[0].scoreboard.runs").value(0))
                .andExpect(jsonPath("$.matches[0].scoreboard.wickets").value(0))
                .andExpect(jsonPath("$.matches[0].scoreboard.overs").value("0.0"))
                .andExpect(jsonPath("$.matches[0].scoreboard.status").value("WAITING"));

        mockMvc.perform(get("/api/matches/demo/balls?since=0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls").isArray())
                .andExpect(jsonPath("$.balls.length()").value(0));

        // Simulate 4 balls
        BallResponse b1 = simulatorService.simulateNextBall("demo");
        BallResponse b2 = simulatorService.simulateNextBall("demo");
        BallResponse b3 = simulatorService.simulateNextBall("demo");
        BallResponse b4 = simulatorService.simulateNextBall("demo");

        assertThat(List.of(b1.seq(), b2.seq(), b3.seq(), b4.seq())).containsExactly(1, 2, 3, 4);

        // Fetch since=2 -> returns strictly seq 3, 4 in ascending order
        MvcResult sinceResult = mockMvc.perform(get("/api/matches/demo/balls?since=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls.length()").value(2))
                .andExpect(jsonPath("$.balls[0].seq").value(3))
                .andExpect(jsonPath("$.balls[1].seq").value(4))
                .andExpect(jsonPath("$.balls[0].batter").isNotEmpty())
                .andExpect(jsonPath("$.balls[0].nonStriker").isNotEmpty())
                .andExpect(jsonPath("$.balls[0].bowler").isNotEmpty())
                .andReturn();

        JsonNode ballsJson = objectMapper.readTree(sinceResult.getResponse().getContentAsString()).get("balls");
        assertThat(ballsJson.get(0).has("isLegal")).isTrue();
        assertThat(ballsJson.get(0).has("isWicket")).isTrue();

        // Fetch since=4 -> empty
        mockMvc.perform(get("/api/matches/demo/balls?since=4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balls.length()").value(0));

        // Invalid since -> 400
        mockMvc.perform(get("/api/matches/demo/balls?since=-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        // Unknown match -> 404
        mockMvc.perform(get("/api/matches/missing/balls?since=0"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));

        // Scoreboard matches exact sum of saved balls (runs + extras, wickets, legal balls)
        int expectedRuns = b1.runs() + b1.extras() + b2.runs() + b2.extras()
                + b3.runs() + b3.extras() + b4.runs() + b4.extras();
        int expectedWickets = (b1.isWicket() ? 1 : 0) + (b2.isWicket() ? 1 : 0)
                + (b3.isWicket() ? 1 : 0) + (b4.isWicket() ? 1 : 0);
        int expectedLegal = (b1.isLegal() ? 1 : 0) + (b2.isLegal() ? 1 : 0)
                + (b3.isLegal() ? 1 : 0) + (b4.isLegal() ? 1 : 0);

        mockMvc.perform(get("/api/matches"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matches[0].lastSeq").value(4))
                .andExpect(jsonPath("$.matches[0].scoreboard.runs").value(expectedRuns))
                .andExpect(jsonPath("$.matches[0].scoreboard.wickets").value(expectedWickets))
                .andExpect(jsonPath("$.matches[0].scoreboard.legalBalls").value(expectedLegal));
    }

    @Test
    void seqIncreasesAcrossCyclesAndOldCyclesArePruned() {
        // Use a 1-over match so 3 cycles finish quickly
        matchRepository.save(new Match("short", 1, "Team One", "Team Two", 1));

        int prevSeq = 0;
        int safety = 0;
        while (safety < 200) {
            BallResponse ball = simulatorService.simulateNextBall("short");
            assertThat(ball.seq()).isGreaterThan(prevSeq);
            prevSeq = ball.seq();
            safety++;

            Match m = matchRepository.findById("short").orElseThrow();
            if (m.getCurrentCycle() >= 3) {
                break;
            }
        }

        Match after = matchRepository.findById("short").orElseThrow();
        assertThat(after.getCurrentCycle()).isEqualTo(3);
        assertThat(after.getLastSeq()).isEqualTo(prevSeq);

        // In application-test.yml retain-cycles=2, so cycle 1 must be pruned once cycle 3 begins!
        List<Ball> remaining = ballRepository.findByMatchIdAndSeqGreaterThanOrderBySeqAsc("short", 0);
        assertThat(remaining).isNotEmpty();
        assertThat(remaining.stream().allMatch(b -> b.getCycle() >= 2)).isTrue();
        assertThat(remaining.getFirst().getSeq()).isGreaterThan(1);

        // Next ball still strictly increments seq after pruning
        BallResponse next = simulatorService.simulateNextBall("short");
        assertThat(next.seq()).isEqualTo(prevSeq + 1);
    }

    @Test
    void simulatorResumesAfterRestartFromPersistedCycleState() {
        // Simulate 5 deliveries
        for (int i = 0; i < 5; i++) {
            simulatorService.simulateNextBall("demo");
        }
        Match before = matchRepository.findById("demo").orElseThrow();
        int lastSeqBefore = before.getLastSeq();
        int cycleBefore = before.getCurrentCycle();

        // Next call simulates a fresh stateless restart read strictly from DB
        BallResponse resumed = simulatorService.simulateNextBall("demo");
        assertThat(resumed.seq()).isEqualTo(lastSeqBefore + 1);
        assertThat(resumed.cycle()).isEqualTo(cycleBefore);
    }
}
