package com.krikbuzz.live;

import com.krikbuzz.live.ai.GeminiTextClient;
import com.krikbuzz.live.ai.InningsSummaryRepository;
import com.krikbuzz.live.ai.InningsSummaryService;
import com.krikbuzz.live.chat.ChatMessageRepository;
import com.krikbuzz.live.chat.GeminiModerationClient;
import com.krikbuzz.live.chat.GeminiModerationClient.ModerationVerdict;
import com.krikbuzz.live.match.Ball;
import com.krikbuzz.live.match.BallRepository;
import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.prediction.OverScoringService;
import com.krikbuzz.live.prediction.PredictionRepository;
import com.krikbuzz.live.user.UserRepository;
import com.krikbuzz.live.ws.BallWebSocketHub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;

/**
 * Contract tests verifying HTTP status codes, JSON envelopes, field names, value types,
 * auth guards, and privacy invariants for every required REST endpoint and WebSocket message.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ApiContractTest {

    private static final Set<String> SCOREBOARD_KEYS = Set.of(
            "cycle", "innings", "battingTeam", "bowlingTeam",
            "runs", "wickets", "legalBalls", "overs", "totalOvers", "runRate",
            "target", "requiredRunRate", "runsRequired", "ballsRemaining",
            "striker", "nonStriker", "bowler", "status", "result", "lastSeq",
            "firstInnings", "secondInnings", "currentOverNo", "currentOverStarted"
    );

    private static final Set<String> BALL_KEYS = Set.of(
            "seq", "cycle", "innings", "over", "ballInOver", "overDisplay",
            "batter", "nonStriker", "bowler", "runs", "extras", "extraType",
            "isLegal", "isWicket", "wicketType", "dismissedPlayer", "commentary", "createdAt"
    );

    private static final Set<String> BALL_WS_KEYS = Set.of(
            "type", "matchId",
            "seq", "cycle", "innings", "over", "ballInOver", "overDisplay",
            "batter", "nonStriker", "bowler", "runs", "extras", "extraType",
            "isLegal", "isWicket", "wicketType", "dismissedPlayer", "commentary", "createdAt"
    );

    private static final Set<String> COMMENTARY_WS_KEYS = Set.of(
            "type", "matchId", "ballSeq", "commentary", "aiGenerated"
    );

    private static final Set<String> INNINGS_SUMMARY_KEYS = Set.of(
            "id", "matchId", "cycle", "innings", "battingTeam", "bowlingTeam",
            "runs", "wickets", "overs", "summary", "highlights", "source", "createdAt"
    );

    private static final Set<String> INNINGS_SUMMARY_WS_KEYS = Set.of(
            "type", "matchId", "summary"
    );

    private static final Set<String> PREDICTION_KEYS = Set.of(
            "id", "matchId", "cycle", "innings", "over", "bucket",
            "points", "actualRuns", "actualBucket", "status", "createdAt", "scoredAt"
    );

    private static final Set<String> LEADERBOARD_ENTRY_KEYS = Set.of(
            "rank", "userId", "name", "points", "predictionsScored", "exactHits", "neighbourHits"
    );

    private static final Set<String> CHAT_MESSAGE_KEYS = Set.of(
            "id", "matchId", "userId", "senderName", "text", "createdAt"
    );

    private static final Set<String> CHAT_WS_KEYS = Set.of(
            "type", "id", "matchId", "userId", "senderName", "text", "createdAt"
    );

    @LocalServerPort
    private int port;

    @Value("${app.security.admin-email}")
    private String adminEmail;

    @Value("${app.security.admin-password}")
    private String adminPassword;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private BallRepository ballRepository;

    @Autowired
    private PredictionRepository predictionRepository;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private InningsSummaryRepository inningsSummaryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OverScoringService overScoringService;

    @Autowired
    private InningsSummaryService inningsSummaryService;

    @Autowired
    private BallWebSocketHub ballWebSocketHub;

    @MockitoBean
    private GeminiTextClient geminiTextClient;

    @MockitoBean
    private GeminiModerationClient geminiModerationClient;

    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final List<WebSocket> openSockets = new ArrayList<>();

    @BeforeEach
    void setUp() {
        reset(geminiTextClient, geminiModerationClient);
        when(geminiTextClient.isConfigured()).thenReturn(false);
        when(geminiModerationClient.isConfigured()).thenReturn(true);
        when(geminiModerationClient.check(anyString())).thenAnswer(inv -> {
            String text = inv.getArgument(0, String.class);
            return text.contains("BAD_ABUSE")
                    ? new ModerationVerdict(false, "abusive content")
                    : new ModerationVerdict(true, "ok");
        });

        inningsSummaryRepository.deleteAll();
        chatMessageRepository.deleteAll();
        predictionRepository.deleteAll();
        ballRepository.deleteAll();
        matchRepository.deleteAll();
        userRepository.findAll().stream()
                .filter(u -> u.getEmail().endsWith("@contract.test"))
                .forEach(userRepository::delete);

        matchRepository.save(new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 1));
    }

    @AfterEach
    void tearDown() {
        for (WebSocket ws : openSockets) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                ws.abort();
            }
        }
        openSockets.clear();
    }

    @Test
    void healthAndAuthEndpointsFollowContract() throws Exception {
        // GET /api/health
        HttpResponse<String> health = get("/api/health", null);
        assertThat(health.statusCode()).isEqualTo(200);
        JsonNode healthJson = parse(health);
        assertKeys(healthJson, Set.of("status"));
        assertThat(healthJson.get("status").asString()).isEqualTo("ok");

        // POST /api/auth/signup -> 201 (ignores injected role=ADMIN)
        String signupBody = objectMapper.writeValueAsString(Map.of(
                "email", "fan1@contract.test",
                "password", "Password123!",
                "name", "Contract Fan",
                "role", "ADMIN"
        ));
        HttpResponse<String> signup = post("/api/auth/signup", signupBody, null);
        assertThat(signup.statusCode()).isEqualTo(201);
        JsonNode signupJson = parse(signup);
        assertKeys(signupJson, Set.of("token", "user"));
        assertThat(signupJson.get("token").asString()).isNotBlank();
        JsonNode signupUser = signupJson.get("user");
        assertKeys(signupUser, Set.of("id", "email", "name", "role"));
        assertThat(signupUser.get("id").isIntegralNumber()).isTrue();
        assertThat(signupUser.get("email").asString()).isEqualTo("fan1@contract.test");
        assertThat(signupUser.get("name").asString()).isEqualTo("Contract Fan");
        assertThat(signupUser.get("role").asString()).isEqualTo("FAN");
        assertThat(signup.body()).doesNotContain("passwordHash");

        // Duplicate signup -> 409 email_exists
        HttpResponse<String> dup = post("/api/auth/signup", signupBody, null);
        assertThat(dup.statusCode()).isEqualTo(409);
        assertErrorEnvelope(parse(dup), "email_exists", false);

        // Invalid signup -> 400 validation_error with fields map
        HttpResponse<String> invalidSignup = post("/api/auth/signup", "{\"email\":\"bad\",\"password\":\"123\",\"name\":\"\"}", null);
        assertThat(invalidSignup.statusCode()).isEqualTo(400);
        assertErrorEnvelope(parse(invalidSignup), "validation_error", true);

        // POST /api/auth/login (wrong password) -> 401 invalid_credentials
        String badLoginBody = objectMapper.writeValueAsString(Map.of(
                "email", "fan1@contract.test",
                "password", "WrongPassword!"
        ));
        HttpResponse<String> badLogin = post("/api/auth/login", badLoginBody, null);
        assertThat(badLogin.statusCode()).isEqualTo(401);
        assertErrorEnvelope(parse(badLogin), "invalid_credentials", false);

        // POST /api/auth/login (valid) -> 200
        String loginBody = objectMapper.writeValueAsString(Map.of(
                "email", "fan1@contract.test",
                "password", "Password123!"
        ));
        HttpResponse<String> login = post("/api/auth/login", loginBody, null);
        assertThat(login.statusCode()).isEqualTo(200);
        JsonNode loginJson = parse(login);
        assertKeys(loginJson, Set.of("token", "user"));
        assertKeys(loginJson.get("user"), Set.of("id", "email", "name", "role"));
    }

    @Test
    void matchesBallsAndSimulateEndpointsFollowContract() throws Exception {
        String fanToken = signupFan("matchfan@contract.test", "Match Fan");
        String adminToken = login(adminEmail, adminPassword);

        // GET /api/matches
        HttpResponse<String> matchesRes = get("/api/matches", null);
        assertThat(matchesRes.statusCode()).isEqualTo(200);
        JsonNode matchesRoot = parse(matchesRes);
        assertKeys(matchesRoot, Set.of("matches"));
        assertThat(matchesRoot.get("matches").isArray()).isTrue();
        assertThat(matchesRoot.get("matches")).hasSize(1);
        JsonNode match = matchesRoot.get("matches").get(0);
        assertKeys(match, Set.of("id", "teamOne", "teamTwo", "totalOvers", "currentCycle", "lastSeq", "scoreboard"));
        assertThat(match.get("id").asString()).isEqualTo("demo");
        assertThat(match.get("totalOvers").isIntegralNumber()).isTrue();
        assertThat(match.get("currentCycle").isIntegralNumber()).isTrue();
        assertThat(match.get("lastSeq").isIntegralNumber()).isTrue();
        assertKeys(match.get("scoreboard"), SCOREBOARD_KEYS);
        assertThat(match.get("scoreboard").get("status").asString()).isEqualTo("WAITING");
        assertThat(match.get("scoreboard").get("currentOverStarted").isBoolean()).isTrue();

        // POST /api/matches/{id}/simulate auth guards
        HttpResponse<String> simUnauth = post("/api/matches/demo/simulate", "", null);
        assertThat(simUnauth.statusCode()).isEqualTo(401);
        assertErrorEnvelope(parse(simUnauth), "unauthorized", false);

        HttpResponse<String> simFan = post("/api/matches/demo/simulate", "", fanToken);
        assertThat(simFan.statusCode()).isEqualTo(403);
        assertErrorEnvelope(parse(simFan), "forbidden", false);

        HttpResponse<String> simMissing = post("/api/matches/missing/simulate", "", adminToken);
        assertThat(simMissing.statusCode()).isEqualTo(404);
        assertErrorEnvelope(parse(simMissing), "not_found", false);

        // POST /api/matches/{id}/simulate (ADMIN) -> 200
        HttpResponse<String> simOk = post("/api/matches/demo/simulate", "", adminToken);
        assertThat(simOk.statusCode()).isEqualTo(200);
        JsonNode simJson = parse(simOk);
        assertKeys(simJson, Set.of("status", "matchId", "message", "ball"));
        assertThat(simJson.get("status").asString()).isEqualTo("accepted");
        assertThat(simJson.get("matchId").asString()).isEqualTo("demo");
        assertThat(simJson.get("message").asString()).isNotBlank();
        assertBallNode(simJson.get("ball"));

        // GET /api/matches/{id}/balls?since=0
        HttpResponse<String> ballsRes = get("/api/matches/demo/balls?since=0", null);
        assertThat(ballsRes.statusCode()).isEqualTo(200);
        JsonNode ballsRoot = parse(ballsRes);
        assertKeys(ballsRoot, Set.of("balls"));
        assertThat(ballsRoot.get("balls")).hasSize(1);
        assertBallNode(ballsRoot.get("balls").get(0));

        // Error cases
        assertThat(get("/api/matches/demo/balls?since=-1", null).statusCode()).isEqualTo(400);
        assertThat(get("/api/matches/demo/balls?since=abc", null).statusCode()).isEqualTo(400);
        assertThat(get("/api/matches/missing/balls?since=0", null).statusCode()).isEqualTo(404);
    }

    @Test
    void predictionsAndLeaderboardEndpointsFollowContract() throws Exception {
        String fanToken = signupFan("predfan@contract.test", "Pred Fan");

        // Auth guards
        assertThat(post("/api/matches/demo/predictions", "{\"innings\":1,\"over\":0,\"bucket\":\"6-10\"}", null).statusCode()).isEqualTo(401);
        assertThat(get("/api/matches/demo/predictions", null).statusCode()).isEqualTo(401);

        // Validation error
        HttpResponse<String> badBucket = post("/api/matches/demo/predictions", "{\"innings\":1,\"over\":0,\"bucket\":\"99+\"}", fanToken);
        assertThat(badBucket.statusCode()).isEqualTo(400);
        assertErrorEnvelope(parse(badBucket), "bad_request", false);

        // POST /api/matches/{id}/predictions -> 201
        HttpResponse<String> createdRes = post("/api/matches/demo/predictions", "{\"innings\":1,\"over\":0,\"bucket\":\"6-10\"}", fanToken);
        assertThat(createdRes.statusCode()).isEqualTo(201);
        JsonNode created = parse(createdRes);
        assertPredictionNode(created);
        assertThat(created.get("status").asString()).isEqualTo("PENDING");
        assertThat(created.get("bucket").asString()).isEqualTo("6-10");
        assertThat(created.get("points").isNull()).isTrue();

        // Duplicate prediction -> 409 prediction_exists
        HttpResponse<String> dup = post("/api/matches/demo/predictions", "{\"innings\":1,\"over\":0,\"bucket\":\"0-5\"}", fanToken);
        assertThat(dup.statusCode()).isEqualTo(409);
        assertErrorEnvelope(parse(dup), "prediction_exists", false);

        // GET /api/matches/{id}/predictions -> 200
        HttpResponse<String> myRes = get("/api/matches/demo/predictions?allCycles=true", fanToken);
        assertThat(myRes.statusCode()).isEqualTo(200);
        JsonNode myRoot = parse(myRes);
        assertKeys(myRoot, Set.of("matchId", "currentCycle", "predictions"));
        assertThat(myRoot.get("matchId").asString()).isEqualTo("demo");
        assertThat(myRoot.get("currentCycle").isIntegralNumber()).isTrue();
        assertThat(myRoot.get("predictions")).hasSize(1);
        assertPredictionNode(myRoot.get("predictions").get(0));

        // Seed a completed over (total 8 runs -> bucket 6-10 -> exact 10 pts) and score it
        seedSixLegalBallsInnings1(1);
        overScoringService.scoreCompletedOver("demo", 1, 1, 0);

        // Started/finished over -> 409 over_locked for a different user
        String fan2Token = signupFan("predfan2@contract.test", "Pred Fan 2");
        HttpResponse<String> locked = post("/api/matches/demo/predictions", "{\"innings\":1,\"over\":0,\"bucket\":\"0-5\"}", fan2Token);
        assertThat(locked.statusCode()).isEqualTo(409);
        assertErrorEnvelope(parse(locked), "over_locked", false);

        // GET /api/matches/{id}/leaderboard (public, no email leaked)
        HttpResponse<String> lbRes = get("/api/matches/demo/leaderboard?cycle=1", null);
        assertThat(lbRes.statusCode()).isEqualTo(200);
        assertThat(lbRes.body()).doesNotContain("@contract.test");
        JsonNode lb = parse(lbRes);
        assertKeys(lb, Set.of("matchId", "currentCycle", "cycleFilter", "totalScoredPredictions", "entries"));
        assertThat(lb.get("matchId").asString()).isEqualTo("demo");
        assertThat(lb.get("cycleFilter").asInt()).isEqualTo(1);
        assertThat(lb.get("totalScoredPredictions").asLong()).isEqualTo(1);
        assertThat(lb.get("entries")).hasSize(1);
        JsonNode entry = lb.get("entries").get(0);
        assertKeys(entry, LEADERBOARD_ENTRY_KEYS);
        assertThat(entry.get("rank").asInt()).isEqualTo(1);
        assertThat(entry.get("points").asLong()).isEqualTo(10);
        assertThat(entry.get("exactHits").asLong()).isEqualTo(1);
        assertThat(entry.get("neighbourHits").asLong()).isZero();

        assertThat(get("/api/matches/demo/leaderboard?cycle=0", null).statusCode()).isEqualTo(400);
        assertThat(get("/api/matches/missing/leaderboard", null).statusCode()).isEqualTo(404);
    }

    @Test
    void chatAskAndSummariesEndpointsFollowContract() throws Exception {
        String fanToken = signupFan("socialfan@contract.test", "Social Fan");

        // Seed completed innings 1 (8 runs, 0 wickets, 1.0 over)
        seedSixLegalBallsInnings1(1);

        // POST /api/matches/{id}/chat auth & validation & moderation
        assertThat(post("/api/matches/demo/chat", "{\"text\":\"Hi\"}", null).statusCode()).isEqualTo(401);
        assertThat(post("/api/matches/demo/chat", "{\"text\":\"   \"}", fanToken).statusCode()).isEqualTo(400);
        HttpResponse<String> rejected = post("/api/matches/demo/chat", "{\"text\":\"BAD_ABUSE\"}", fanToken);
        assertThat(rejected.statusCode()).isEqualTo(422);
        assertErrorEnvelope(parse(rejected), "moderation_rejected", false);

        HttpResponse<String> chatPost = post("/api/matches/demo/chat", "{\"text\":\"Nice over!\"}", fanToken);
        assertThat(chatPost.statusCode()).isEqualTo(201);
        assertThat(chatPost.body()).doesNotContain("@contract.test");
        JsonNode chatMsg = parse(chatPost);
        assertKeys(chatMsg, CHAT_MESSAGE_KEYS);
        assertThat(chatMsg.get("id").isIntegralNumber()).isTrue();
        assertThat(chatMsg.get("userId").isIntegralNumber()).isTrue();
        assertThat(chatMsg.get("senderName").asString()).isEqualTo("Social Fan");
        assertThat(chatMsg.get("text").asString()).isEqualTo("Nice over!");

        // GET /api/matches/{id}/chat?limit=10
        HttpResponse<String> chatHist = get("/api/matches/demo/chat?limit=10", null);
        assertThat(chatHist.statusCode()).isEqualTo(200);
        assertThat(chatHist.body()).doesNotContain("@contract.test");
        JsonNode chatRoot = parse(chatHist);
        assertKeys(chatRoot, Set.of("matchId", "messages"));
        assertThat(chatRoot.get("messages")).hasSize(1);
        assertKeys(chatRoot.get("messages").get(0), CHAT_MESSAGE_KEYS);
        assertThat(get("/api/matches/missing/chat", null).statusCode()).isEqualTo(404);

        // POST /api/matches/{id}/ask
        assertThat(post("/api/matches/demo/ask", "{\"question\":\"What is the score?\"}", null).statusCode()).isEqualTo(401);
        assertThat(post("/api/matches/demo/ask", "{\"question\":\"   \"}", fanToken).statusCode()).isEqualTo(400);
        HttpResponse<String> askRes = post("/api/matches/demo/ask", "{\"question\":\"What is the score?\"}", fanToken);
        assertThat(askRes.statusCode()).isEqualTo(200);
        JsonNode askJson = parse(askRes);
        assertKeys(askJson, Set.of("answer"));
        assertThat(askJson.get("answer").isString()).isTrue();
        assertThat(askJson.get("answer").asString()).isNotBlank();

        // GET /api/matches/{id}/summaries?cycle=1 (auto-backfills finished innings 1)
        HttpResponse<String> sumRes = get("/api/matches/demo/summaries?cycle=1", null);
        assertThat(sumRes.statusCode()).isEqualTo(200);
        JsonNode sumRoot = parse(sumRes);
        assertKeys(sumRoot, Set.of("matchId", "summaries"));
        assertThat(sumRoot.get("matchId").asString()).isEqualTo("demo");
        assertThat(sumRoot.get("summaries")).hasSize(1);
        assertSummaryNode(sumRoot.get("summaries").get(0));
        assertThat(get("/api/matches/demo/summaries?cycle=0", null).statusCode()).isEqualTo(400);
        assertThat(get("/api/matches/missing/summaries", null).statusCode()).isEqualTo(404);
    }

    @Test
    void webSocketBallCommentarySummaryAndChatMessagesFollowContract() throws Exception {
        String adminToken = login(adminEmail, adminPassword);
        String fanToken = signupFan("wsfan@contract.test", "WS Fan");

        // Handshake error contracts
        assertHandshakeStatus("/ws", 400);
        assertHandshakeStatus("/ws?matchId=demo&since=-1", 400);
        assertHandshakeStatus("/ws?matchId=missing&since=0", 404);
        assertHandshakeStatus("/ws/chat", 400);
        assertHandshakeStatus("/ws/chat?matchId=missing", 404);

        RecordingClient ballClient = connectWs("/ws?matchId=demo&since=0");
        RecordingClient chatClient = connectWs("/ws/chat?matchId=demo");

        // 1. Live "ball" message (triggered via real admin simulate endpoint)
        HttpResponse<String> simRes = post("/api/matches/demo/simulate", "", adminToken);
        assertThat(simRes.statusCode()).isEqualTo(200);
        JsonNode ballFrame = ballClient.awaitType("ball", 5, TimeUnit.SECONDS);
        assertThat(ballFrame).isNotNull();
        assertKeys(ballFrame, BALL_WS_KEYS);
        assertThat(ballFrame.get("type").asString()).isEqualTo("ball");
        assertThat(ballFrame.get("matchId").asString()).isEqualTo("demo");
        assertThat(ballFrame.get("seq").isIntegralNumber()).isTrue();
        assertThat(ballFrame.get("isLegal").isBoolean()).isTrue();
        assertThat(ballFrame.get("isWicket").isBoolean()).isTrue();
        int liveSeq = ballFrame.get("seq").asInt();

        // 2. Live "commentary" upgrade message
        ballWebSocketHub.publishCommentary("demo", liveSeq, "Crisp stroke for the live feed!");
        JsonNode commFrame = ballClient.awaitType("commentary", 5, TimeUnit.SECONDS);
        assertThat(commFrame).isNotNull();
        assertKeys(commFrame, COMMENTARY_WS_KEYS);
        assertThat(commFrame.get("type").asString()).isEqualTo("commentary");
        assertThat(commFrame.get("matchId").asString()).isEqualTo("demo");
        assertThat(commFrame.get("ballSeq").asInt()).isEqualTo(liveSeq);
        assertThat(commFrame.get("commentary").asString()).isEqualTo("Crisp stroke for the live feed!");
        assertThat(commFrame.get("aiGenerated").isBoolean()).isTrue();
        assertThat(commFrame.get("aiGenerated").asBoolean()).isTrue();

        // 3. Live "innings_summary" message (via real InningsSummaryService.generateAndStore)
        ballRepository.deleteAll();
        seedSixLegalBallsInnings1(1);
        when(geminiTextClient.isConfigured()).thenReturn(false);
        inningsSummaryService.generateAndStore("demo", 1, 1);

        JsonNode summaryFrame = ballClient.awaitType("innings_summary", 5, TimeUnit.SECONDS);
        assertThat(summaryFrame).isNotNull();
        assertKeys(summaryFrame, INNINGS_SUMMARY_WS_KEYS);
        assertThat(summaryFrame.get("type").asString()).isEqualTo("innings_summary");
        assertThat(summaryFrame.get("matchId").asString()).isEqualTo("demo");
        assertSummaryNode(summaryFrame.get("summary"));

        // 4. Live "chat" message on /ws/chat
        HttpResponse<String> chatRes = post("/api/matches/demo/chat", "{\"text\":\"Go Mumbai!\"}", fanToken);
        assertThat(chatRes.statusCode()).isEqualTo(201);
        JsonNode chatFrame = chatClient.awaitType("chat", 5, TimeUnit.SECONDS);
        assertThat(chatFrame).isNotNull();
        assertKeys(chatFrame, CHAT_WS_KEYS);
        assertThat(chatFrame.get("type").asString()).isEqualTo("chat");
        assertThat(chatFrame.get("id").isIntegralNumber()).isTrue();
        assertThat(chatFrame.get("userId").isIntegralNumber()).isTrue();
        assertThat(chatFrame.get("matchId").asString()).isEqualTo("demo");
        assertThat(chatFrame.get("senderName").asString()).isEqualTo("WS Fan");
        assertThat(chatFrame.get("text").asString()).isEqualTo("Go Mumbai!");
        assertThat(chatFrame.toString()).doesNotContain("@contract.test");
    }

    private void seedSixLegalBallsInnings1(int cycle) {
        Match match = matchRepository.findById("demo").orElseThrow();
        List<Ball> balls = List.of(
                new Ball("demo", 1, cycle, 1, 0, 1, 1, 0, null, true, false, null, "Rohan Sharma", "Aarav Mehta", "Varun Iyer", null, "Single"),
                new Ball("demo", 2, cycle, 1, 0, 2, 2, 0, null, true, false, null, "Aarav Mehta", "Rohan Sharma", "Varun Iyer", null, "Two"),
                new Ball("demo", 3, cycle, 1, 0, 3, 0, 0, null, true, false, null, "Aarav Mehta", "Rohan Sharma", "Varun Iyer", null, "Dot"),
                new Ball("demo", 4, cycle, 1, 0, 4, 4, 0, null, true, false, null, "Aarav Mehta", "Rohan Sharma", "Varun Iyer", null, "FOUR!"),
                new Ball("demo", 5, cycle, 1, 0, 5, 1, 0, null, true, false, null, "Aarav Mehta", "Rohan Sharma", "Varun Iyer", null, "Single"),
                new Ball("demo", 6, cycle, 1, 0, 6, 0, 0, null, true, false, null, "Rohan Sharma", "Aarav Mehta", "Varun Iyer", null, "Dot")
        );
        ballRepository.saveAll(balls);
        match.setLastSeq(6);
        matchRepository.save(match);
    }

    private void assertBallNode(JsonNode ball) {
        assertKeys(ball, BALL_KEYS);
        assertThat(ball.get("seq").isIntegralNumber()).isTrue();
        assertThat(ball.get("cycle").isIntegralNumber()).isTrue();
        assertThat(ball.get("innings").isIntegralNumber()).isTrue();
        assertThat(ball.get("over").isIntegralNumber()).isTrue();
        assertThat(ball.get("ballInOver").isIntegralNumber()).isTrue();
        assertThat(ball.get("overDisplay").isString()).isTrue();
        assertThat(ball.get("runs").isIntegralNumber()).isTrue();
        assertThat(ball.get("extras").isIntegralNumber()).isTrue();
        assertThat(ball.get("isLegal").isBoolean()).isTrue();
        assertThat(ball.get("isWicket").isBoolean()).isTrue();
        assertThat(ball.get("commentary").isString()).isTrue();
        assertThat(ball.get("createdAt").isString()).isTrue();
    }

    private void assertPredictionNode(JsonNode pred) {
        assertKeys(pred, PREDICTION_KEYS);
        assertThat(pred.get("id").isIntegralNumber()).isTrue();
        assertThat(pred.get("matchId").asString()).isEqualTo("demo");
        assertThat(pred.get("cycle").isIntegralNumber()).isTrue();
        assertThat(pred.get("innings").isIntegralNumber()).isTrue();
        assertThat(pred.get("over").isIntegralNumber()).isTrue();
        assertThat(pred.get("bucket").asString()).isIn("0-5", "6-10", "11+");
        assertThat(pred.get("status").asString()).isIn("PENDING", "SCORED");
        assertThat(pred.get("createdAt").isString()).isTrue();
    }

    private void assertSummaryNode(JsonNode summary) {
        assertKeys(summary, INNINGS_SUMMARY_KEYS);
        assertThat(summary.get("id").isIntegralNumber()).isTrue();
        assertThat(summary.get("matchId").asString()).isEqualTo("demo");
        assertThat(summary.get("cycle").isIntegralNumber()).isTrue();
        assertThat(summary.get("innings").asInt()).isIn(1, 2);
        assertThat(summary.get("runs").isIntegralNumber()).isTrue();
        assertThat(summary.get("wickets").isIntegralNumber()).isTrue();
        assertThat(summary.get("overs").isString()).isTrue();
        assertThat(summary.get("summary").asString()).isNotBlank();
        assertThat(summary.get("highlights").isArray()).isTrue();
        assertThat(summary.get("highlights")).hasSize(3);
        assertThat(summary.get("source").asString()).isIn("GEMINI", "TEMPLATE");
        assertThat(summary.get("createdAt").isString()).isTrue();
    }

    private static void assertErrorEnvelope(JsonNode body, String expectedError, boolean expectFields) {
        Set<String> expectedKeys = expectFields ? Set.of("error", "message", "fields") : Set.of("error", "message");
        assertKeys(body, expectedKeys);
        assertThat(body.get("error").asString()).isEqualTo(expectedError);
        assertThat(body.get("message").asString()).isNotBlank();
        if (expectFields) {
            assertThat(body.get("fields").isObject()).isTrue();
        }
    }

    private static void assertKeys(JsonNode node, Set<String> expectedKeys) {
        assertThat(node).isNotNull();
        assertThat(node.isObject()).isTrue();
        Set<String> actual = new HashSet<>(node.propertyNames());
        assertThat(actual).isEqualTo(expectedKeys);
    }

    private JsonNode parse(HttpResponse<String> response) {
        return objectMapper.readTree(response.body());
    }

    private String signupFan(String email, String name) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "email", email,
                "password", "Password123!",
                "name", name
        ));
        HttpResponse<String> res = post("/api/auth/signup", body, null);
        assertThat(res.statusCode()).isEqualTo(201);
        return parse(res).get("token").asString();
    }

    private String login(String email, String password) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "email", email,
                "password", password
        ));
        HttpResponse<String> res = post("/api/auth/login", body, null);
        assertThat(res.statusCode()).isEqualTo(200);
        return parse(res).get("token").asString();
    }

    private HttpResponse<String> get(String path, String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String jsonBody, String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertHandshakeStatus(String path, int expectedStatus) {
        CompletableFuture<WebSocket> future = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + path), new WebSocket.Listener() {});

        assertThatThrownBy(() -> future.get(3, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(WebSocketHandshakeException.class)
                .satisfies(ex -> {
                    WebSocketHandshakeException wsEx = (WebSocketHandshakeException) ex.getCause();
                    assertThat(wsEx.getResponse().statusCode()).isEqualTo(expectedStatus);
                });
    }

    private RecordingClient connectWs(String path) throws Exception {
        List<JsonNode> received = new CopyOnWriteArrayList<>();
        StringBuilder partial = new StringBuilder();
        WebSocket.Listener listener = new WebSocket.Listener() {
            @Override
            public void onOpen(WebSocket webSocket) {
                webSocket.request(1);
            }

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                partial.append(data);
                if (last) {
                    received.add(objectMapper.readTree(partial.toString()));
                    partial.setLength(0);
                }
                webSocket.request(1);
                return CompletableFuture.completedFuture(null);
            }
        };
        WebSocket ws = httpClient.newWebSocketBuilder()
                .buildAsync(URI.create("ws://localhost:" + port + path), listener)
                .get(5, TimeUnit.SECONDS);
        openSockets.add(ws);
        return new RecordingClient(received);
    }

    private record RecordingClient(List<JsonNode> messages) {
        JsonNode awaitType(String type, long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (System.nanoTime() < deadline) {
                for (JsonNode msg : messages) {
                    if (type.equals(msg.path("type").asString())) {
                        return msg;
                    }
                }
                Thread.sleep(20);
            }
            return null;
        }
    }
}
