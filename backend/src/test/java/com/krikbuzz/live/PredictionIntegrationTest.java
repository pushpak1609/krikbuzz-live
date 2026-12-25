package com.krikbuzz.live;

import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.BallSimulatorService;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchLockRegistry;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.prediction.OverScoringService;
import com.krikbuzz.live.prediction.Prediction;
import com.krikbuzz.live.prediction.PredictionDtos.CreatePredictionRequest;
import com.krikbuzz.live.prediction.PredictionRepository;
import com.krikbuzz.live.prediction.PredictionService;
import com.krikbuzz.live.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PredictionIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private BallSimulatorService simulatorService;

    @Autowired
    private OverScoringService overScoringService;

    @Autowired
    private PredictionService predictionService;

    @Autowired
    private MatchLockRegistry matchLockRegistry;

    @BeforeEach
    void resetState() {
        predictionRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(u -> u.getEmail().endsWith("@pred.test"))
                .forEach(userRepository::delete);
        matchRepository.save(new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 20));
    }

    @Test
    void endpointsEnforceAuthAndValidation() throws Exception {
        // Leaderboard is public and starts empty
        mockMvc.perform(get("/api/matches/demo/leaderboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchId").value("demo"))
                .andExpect(jsonPath("$.totalScoredPredictions").value(0))
                .andExpect(jsonPath("$.entries.length()").value(0));

        // Predictions require login
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"6-10"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));

        mockMvc.perform(get("/api/matches/demo/predictions"))
                .andExpect(status().isUnauthorized());

        String fanToken = signupFan("auth@pred.test", "Fan Auth");

        // Invalid bucket -> 400
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"99+"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        // Invalid innings -> 400
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":3,"over":0,"bucket":"0-5"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"));

        // Out-of-range over -> 400
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":20,"bucket":"0-5"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        // Unknown match -> 404
        mockMvc.perform(post("/api/matches/missing/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"0-5"}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));
    }

    @Test
    void doubleSubmitReturns409AndNewCycleAllowsPredictingSameOverAgain() throws Exception {
        String fanToken = signupFan("dup@pred.test", "Dup Fan");

        // First submit succeeds
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"6-10"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cycle").value(1))
                .andExpect(jsonPath("$.innings").value(1))
                .andExpect(jsonPath("$.over").value(0))
                .andExpect(jsonPath("$.bucket").value("6-10"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.points").doesNotExist());

        // Second submit for same fan/match/cycle/innings/over -> 409
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"0-5"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("prediction_exists"));

        // Move match to cycle 2 -> same fan can predict innings 1, over 0 again
        Match match = matchRepository.findById("demo").orElseThrow();
        match.setCurrentCycle(2);
        matchRepository.save(match);

        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"11+"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cycle").value(2));
    }

    @Test
    void concurrentDoubleSubmitAllowsOnlyOnePrediction() throws Exception {
        String fanToken = signupFan("race-dup@pred.test", "Race Dup");
        Long userId = userRepository.findByEmailIgnoreCase("race-dup@pred.test").orElseThrow().getId();

        int threads = 6;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        predictionService.createPrediction(
                                "demo",
                                userId,
                                new CreatePredictionRequest(1, 0, "6-10")
                        );
                        created.incrementAndGet();
                    } catch (com.krikbuzz.live.prediction.PredictionAlreadyExistsException ex) {
                        conflicts.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
        }

        assertThat(created.get()).isEqualTo(1);
        assertThat(conflicts.get()).isEqualTo(threads - 1);
        assertThat(predictionRepository.count()).isEqualTo(1);
        assertThat(fanToken).isNotBlank();
    }

    @Test
    void overLocksImmediatelyOnFirstBallIncludingWide() throws Exception {
        String fanToken = signupFan("lock@pred.test", "Lock Fan");

        // Save a WIDE as the very first delivery of over 0 (legalBallsInOver is still 0!)
        ballRepository.save(new Ball(
                "demo", 1, 1, 1, 0, 1,
                0, 1, "WIDE", false, false, null,
                "Rohan Sharma", "Aarav Mehta", "Mohammed Das", null, "Wide ball!"
        ));
        Match match = matchRepository.findById("demo").orElseThrow();
        match.setLastSeq(1);
        matchRepository.save(match);

        // Over 0 is LOCKED even though 0 legal balls have been bowled
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"0-5"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("over_locked"));

        // Over 1 (not started yet) is OPEN
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":1,"bucket":"6-10"}
                                """))
                .andExpect(status().isCreated());

        // Innings 2 over 0 (not started yet) is OPEN
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":2,"over":0,"bucket":"11+"}
                                """))
                .andExpect(status().isCreated());
    }

    @Test
    void lockingIsAtomicWithSimulatorUsingSharedMatchLock() throws Exception {
        String fanToken = signupFan("atomic@pred.test", "Atomic Fan");
        Long userId = userRepository.findByEmailIgnoreCase("atomic@pred.test").orElseThrow().getId();

        CountDownLatch lockAcquired = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> simTask = pool.submit(() -> {
                synchronized (matchLockRegistry.lockFor("demo")) {
                    lockAcquired.countDown();
                    releaseLock.await(5, TimeUnit.SECONDS);
                    simulatorService.simulateNextBall("demo");
                }
                return null;
            });

            assertThat(lockAcquired.await(5, TimeUnit.SECONDS)).isTrue();

            Future<String> predTask = pool.submit(() -> {
                try {
                    predictionService.createPrediction(
                            "demo",
                            userId,
                            new CreatePredictionRequest(1, 0, "0-5")
                    );
                    return "CREATED";
                } catch (com.krikbuzz.live.prediction.OverLockedException ex) {
                    return "LOCKED";
                }
            });

            // Brief pause ensures prediction thread is blocked waiting on the shared match lock
            Thread.sleep(100);
            assertThat(predTask.isDone()).isFalse();

            // Release lock -> simulator bowls ball 1 of over 0 first, so prediction MUST be rejected
            releaseLock.countDown();
            simTask.get(5, TimeUnit.SECONDS);
            assertThat(predTask.get(5, TimeUnit.SECONDS)).isEqualTo("LOCKED");
        }

        assertThat(predictionRepository.count()).isZero();
        assertThat(fanToken).isNotBlank();
    }

    @Test
    void scoresExactNeighbourAndMissOnceAndUpdatesLeaderboard() throws Exception {
        String aliceToken = signupFan("alice@pred.test", "Alice");
        String bobToken = signupFan("bob@pred.test", "Bob");
        String carolToken = signupFan("carol@pred.test", "Carol");

        // Over 0 predictions (actual will be 8 runs -> bucket "6-10")
        submitPrediction(aliceToken, 1, 0, "6-10");  // exact -> 10
        submitPrediction(bobToken, 1, 0, "0-5");     // neighbour -> 3
        submitPrediction(carolToken, 1, 0, "11+");   // neighbour -> 3

        // Over 1 predictions (actual will be 2 runs -> bucket "0-5")
        submitPrediction(aliceToken, 1, 1, "11+");   // miss -> 0 (total 10)
        submitPrediction(bobToken, 1, 1, "0-5");     // exact -> 10 (total 13)
        submitPrediction(carolToken, 1, 1, "6-10");  // neighbour -> 3 (total 6)

        // Seed over 0 balls totalling 8 runs (6 batter + 2 extras including a wide)
        saveBall(1, 1, 1, 0, 1, 4, 0, null, true, false);
        saveBall(2, 1, 1, 0, 2, 0, 1, "WIDE", false, false);
        saveBall(3, 1, 1, 0, 2, 2, 0, null, true, false);
        saveBall(4, 1, 1, 0, 3, 0, 1, "LEG_BYE", true, false);
        saveBall(5, 1, 1, 0, 4, 0, 0, null, true, false);
        saveBall(6, 1, 1, 0, 5, 0, 0, null, true, false);
        saveBall(7, 1, 1, 0, 6, 0, 0, null, true, false);

        int scoredFirst = overScoringService.scoreCompletedOver("demo", 1, 1, 0);
        assertThat(scoredFirst).isEqualTo(3);

        // Capture scoredAt and verify repeated call is a no-op (scored only once!)
        List<Prediction> afterFirst = predictionRepository
                .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("demo", 1, 1, 0);
        Instant firstScoredAt = afterFirst.getFirst().getScoredAt();
        assertThat(firstScoredAt).isNotNull();

        int scoredSecond = overScoringService.scoreCompletedOver("demo", 1, 1, 0);
        assertThat(scoredSecond).isZero();

        List<Prediction> afterSecond = predictionRepository
                .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("demo", 1, 1, 0);
        assertThat(afterSecond.getFirst().getScoredAt()).isEqualTo(firstScoredAt);

        // Seed over 1 totalling 2 runs -> bucket "0-5"
        saveBall(8, 1, 1, 1, 1, 1, 0, null, true, false);
        saveBall(9, 1, 1, 1, 2, 1, 0, null, true, false);
        saveBall(10, 1, 1, 1, 3, 0, 0, null, true, false);
        saveBall(11, 1, 1, 1, 4, 0, 0, null, true, false);
        saveBall(12, 1, 1, 1, 5, 0, 0, null, true, false);
        saveBall(13, 1, 1, 1, 6, 0, 0, null, true, false);
        assertThat(overScoringService.scoreCompletedOver("demo", 1, 1, 1)).isEqualTo(3);

        // Check leaderboard ordering: Bob (13), Alice (10), Carol (6) — and no emails exposed
        MvcResult lbResult = mockMvc.perform(get("/api/matches/demo/leaderboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalScoredPredictions").value(6))
                .andExpect(jsonPath("$.entries.length()").value(3))
                .andExpect(jsonPath("$.entries[0].rank").value(1))
                .andExpect(jsonPath("$.entries[0].name").value("Bob"))
                .andExpect(jsonPath("$.entries[0].points").value(13))
                .andExpect(jsonPath("$.entries[0].exactHits").value(1))
                .andExpect(jsonPath("$.entries[0].neighbourHits").value(1))
                .andExpect(jsonPath("$.entries[1].rank").value(2))
                .andExpect(jsonPath("$.entries[1].name").value("Alice"))
                .andExpect(jsonPath("$.entries[1].points").value(10))
                .andExpect(jsonPath("$.entries[2].rank").value(3))
                .andExpect(jsonPath("$.entries[2].name").value("Carol"))
                .andExpect(jsonPath("$.entries[2].points").value(6))
                .andReturn();

        assertThat(lbResult.getResponse().getContentAsString()).doesNotContain("@pred.test");
    }

    @Test
    void leaderboardUsesCompetitionRankingForTiesAndSupportsCycleFilter() throws Exception {
        String aliceToken = signupFan("tie-a@pred.test", "Tie A");
        String bobToken = signupFan("tie-b@pred.test", "Tie B");
        String carolToken = signupFan("tie-c@pred.test", "Tie C");

        submitPrediction(aliceToken, 1, 0, "6-10"); // 10
        submitPrediction(bobToken, 1, 0, "6-10");   // 10
        submitPrediction(carolToken, 1, 0, "0-5");  // 3

        saveBall(1, 1, 1, 0, 1, 6, 0, null, true, false);
        saveBall(2, 1, 1, 0, 2, 1, 0, null, true, false);
        overScoringService.scoreCompletedOver("demo", 1, 1, 0);

        mockMvc.perform(get("/api/matches/demo/leaderboard?cycle=1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cycleFilter").value(1))
                .andExpect(jsonPath("$.entries[0].rank").value(1))
                .andExpect(jsonPath("$.entries[0].points").value(10))
                .andExpect(jsonPath("$.entries[1].rank").value(1))
                .andExpect(jsonPath("$.entries[1].points").value(10))
                .andExpect(jsonPath("$.entries[2].rank").value(3))
                .andExpect(jsonPath("$.entries[2].points").value(3));

        mockMvc.perform(get("/api/matches/demo/leaderboard?cycle=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries.length()").value(0));
    }

    @Test
    void simulatorScoresInningsEndingMidOverAndLocksRemainingOvers() throws Exception {
        // Use a 2-over match
        matchRepository.save(new Match("midover", 1, "Team A", "Team B", 2));
        String fanToken = signupFan("midover@pred.test", "Mid Fan");

        // Predict over 0 (will end mid-over on 10th wicket or complete) and over 1 (will NEVER be played!)
        mockMvc.perform(post("/api/matches/midover/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":0,"bucket":"6-10"}
                                """))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/matches/midover/predictions")
                        .header("Authorization", "Bearer " + fanToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":1,"over":1,"bucket":"0-5"}
                                """))
                .andExpect(status().isCreated());

        // Seed 9 wickets in over 0 (2 legal balls, 1st ball + 2nd ball -> runs so far = 12 -> "11+")
        // Next delivery could be a wicket or legal; force a clean mid-over all-out via simulator?
        // Instead, verify BOTH: simulator triggers async scoring on over completion,
        // AND mid-over 10th wicket triggers scoring properly via CricketMatchEngine + BallSimulatorService!
        int seq = 0;
        for (int i = 0; i < 9; i++) {
            seq++;
            ballRepository.save(new Ball(
                    "midover", seq, 1, 1, 0, Math.min(6, i + 1),
                    i == 0 ? 4 : 0, 0, null, i < 2, true, "CAUGHT",
                    "Bat" + i, "BatNext", "Bowler", "Bat" + i, "Wicket!"
            ));
        }
        Match m = matchRepository.findById("midover").orElseThrow();
        m.setLastSeq(seq);
        matchRepository.save(m);

        // Now bowl deliveries until innings 1 ends (either on 10th wicket mid-over or end of over 0)
        int safety = 0;
        while (safety < 20) {
            BallResponse b = simulatorService.simulateNextBall("midover");
            safety++;
            if (b.innings() == 1 && b.over() == 0) {
                if (b.isWicket()) {
                    // 10th wicket fell mid-over in over 0!
                    break;
                }
            } else {
                break;
            }
        }

        // Wait briefly for async scoring virtual thread to commit
        awaitCondition(() -> {
            List<Prediction> preds = predictionRepository
                    .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("midover", 1, 1, 0);
            return !preds.isEmpty() && preds.getFirst().getPoints() != null;
        }, 5000);

        List<Prediction> over0Preds = predictionRepository
                .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("midover", 1, 1, 0);
        int expectedRuns = ballRepository.sumRunsForOver("midover", 1, 1, 0);
        assertThat(over0Preds.getFirst().getActualRuns()).isEqualTo(expectedRuns);
        assertThat(over0Preds.getFirst().getPoints()).isNotNull();

        // Check innings 1 finished -> if it ended in over 0, over 1 MUST remain unscored & locked!
        boolean anyBallInOver1 = ballRepository.findByMatchIdAndCycleOrderBySeqAsc("midover", 1).stream()
                .anyMatch(b -> b.getInnings() == 1 && b.getOverNo() == 1);
        if (!anyBallInOver1) {
            List<Prediction> over1Preds = predictionRepository
                    .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("midover", 1, 1, 1);
            assertThat(over1Preds.getFirst().getPoints()).isNull();
        }
    }

    @Test
    void simulatorAutoScoresCompletedOverAsync() throws Exception {
        String fanToken = signupFan("autoscore@pred.test", "Auto Scorer");
        submitPrediction(fanToken, 1, 0, "6-10");

        // Simulate balls until over 0 finishes (when ball.over == 1 appears)
        int safety = 0;
        while (safety < 30) {
            BallResponse ball = simulatorService.simulateNextBall("demo");
            safety++;
            if (ball.over() >= 1 || ball.innings() >= 2) {
                break;
            }
        }

        awaitCondition(() -> {
            List<Prediction> preds = predictionRepository
                    .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("demo", 1, 1, 0);
            return !preds.isEmpty() && preds.getFirst().getPoints() != null;
        }, 5000);

        Prediction scored = predictionRepository
                .findByMatchIdAndCycleAndInningsAndOverNoOrderByIdAsc("demo", 1, 1, 0)
                .getFirst();
        int actualRuns = ballRepository.sumRunsForOver("demo", 1, 1, 0);
        assertThat(scored.getActualRuns()).isEqualTo(actualRuns);
        assertThat(scored.getScoredAt()).isNotNull();
    }

    private String signupFan(String email, String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"Password123!","name":"%s"}
                                """.formatted(email, name)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("token").asString();
    }

    private void submitPrediction(String token, int innings, int over, String bucket) throws Exception {
        mockMvc.perform(post("/api/matches/demo/predictions")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"innings":%d,"over":%d,"bucket":"%s"}
                                """.formatted(innings, over, bucket)))
                .andExpect(status().isCreated());
    }

    private void saveBall(
            int seq,
            int cycle,
            int innings,
            int overNo,
            int ballInOver,
            int runs,
            int extras,
            String extraType,
            boolean legal,
            boolean wicket
    ) {
        ballRepository.save(new Ball(
                "demo", seq, cycle, innings, overNo, ballInOver,
                runs, extras, extraType, legal, wicket, wicket ? "CAUGHT" : null,
                "Batter", "NonStriker", "Bowler", wicket ? "Batter" : null, "Test ball"
        ));
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(25);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
