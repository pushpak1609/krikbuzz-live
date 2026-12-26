# Krikbuzz Live — Progress

Tracks project requirements, API contract, completed work, and next steps.

## Requirements Checklist

| ID | Area | Requirement | Status | Notes |
| --- | --- | --- | --- | --- |
| M1 | Foundation | Backend (Spring Boot), Frontend (Vite + React + Tailwind), PostgreSQL 17, Flyway schema (`V1`, `V2`, `V3`), Docker Compose | Done | `V1__init.sql` and `V2__ball_simulator.sql` untouched; `V3__predictions.sql` added |
| M2 | Auth & Security | Signup (`FAN`), login, BCrypt hashing, HS256 JWT, seeded `ADMIN`, role-guarded `POST /api/matches/{id}/simulate` | Done | Verified by `AuthIntegrationTest` |
| M3 | Simulator | Looping T20 ball simulator for `demo` (1 ball / 2.5s, 2×20 overs, infinite cycles, survives server restart) | Done | State reconstructed from DB cycle balls; `matches.last_seq` persists monotonically |
| M4 | Cricket Rules & Scoreboard | Wides/no-balls not legal balls, byes/leg-byes, strike rotation, run-outs, 10 wickets / chased target end innings, server-computed scoreboard | Done | Pure `CricketMatchEngine` + unit tests |
| M5 | Match API & Feed UI | Public `GET /api/matches` and `GET /api/matches/{id}/balls?since=<seq>`, mobile-first scoreboard & live feed (loading/empty/error states) | Done | Upgraded from polling to WebSocket push with event-driven scoreboard refresh |
| M6 | Live Transport | WebSocket push for deliveries (`/ws?matchId=<id>&since=<seq>`, post-commit broadcast, gap/duplicate-free replay handoff, per-session limits, frontend reconnect with backoff) | Done | Verified by `BallWebSocketIntegrationTest`, `BallWebSocketHubTest`, and 50-client load test (`0` missed, `0` duplicates) |
| M7 | Predictions | Over-by-over user predictions, lock rules, scoring, leaderboard | Done | Atomic locking via `MatchLockRegistry` + `FOR UPDATE`, async scoring off ball broadcast, live leaderboard UI, verified by `PredictionBucketTest` & `PredictionIntegrationTest` |
| G1 | Live Chat | Match chat messages persisted & broadcast to connected users | Done | Rate-limited (5/10s atomic), Gemini AI moderation (English/Hindi/Hinglish) with local blocklist fallback, separate `/ws/chat`, mobile UI, verified by 16 new chat tests (`54/54` backend tests pass) |
| G2 | Ops & Capacity | Keep only recent cycles so a 500 MB database never fills up; health check; env-based config | In Progress | Cycle pruning implemented (`SIMULATOR_RETAIN_CYCLES`, default `5`); Docker + Render/Supabase prep done |
| Bonus | AI Features | Grounded per-ball commentary, `/ask` stats assistant, innings summaries (3 highlights) | Done | Async commentary upgrades (`type: "commentary"`), `POST /api/matches/{id}/ask`, `GET /api/matches/{id}/summaries` + `V4__innings_summaries.sql`, strict `NumberGrounder` + offline fallbacks, verified by 17 new mocked-AI tests (`71/71` backend tests pass) |
| Bonus | PWA / Offline | Installable manifest, icons, service worker, offline last scoreboard & recent balls, cache replacement on deploy | Done | Strict allowlist `sw.js` (never caches login, chat, predictions, leaderboard, ask, or WS), build-hash versioning via `frontend/scripts/version-sw.mjs`, public Spring Security paths + `no-cache` headers on `/sw.js`, `"Offline, last updated"` snapshot UI |
| Bonus | Voice Ask | Mic button using browser Web Speech API in Ask Match panel | Done | Fills question box with live transcript, hidden when unsupported, handles denied mic permission and common errors cleanly |
| Bonus | Wicket Web Push | Opt-in/unsubscribe wicket alerts with pure-JDK RFC 8291/8292, `V5__push_subscriptions.sql`, strict endpoint allowlist, async sends, dead cleanup, 1/min/device cooldown | Done | Zero extra Maven deps (512 MB safe); verified by 29 new tests (`121/121` backend tests pass) + SW & Vite build |

---

## API Contract (Current)

### Public Endpoints

#### `GET /api/health`
Returns backend health status.

```json
{ "status": "ok" }
```

#### `POST /api/auth/signup`
Creates a `FAN` account (`role` in request body is ignored).

- Request: `{ "email": "string", "password": "string (8-72 chars)", "name": "string" }`
- Response (`201 Created`): `{ "token": "<jwt>", "user": { "id": 1, "email": "...", "name": "...", "role": "FAN" } }`
- Errors: `400 validation_error`, `409 email_exists`

#### `POST /api/auth/login`
Authenticates an existing user.

- Request: `{ "email": "string", "password": "string" }`
- Response (`200 OK`): `{ "token": "<jwt>", "user": { "id": 1, "email": "...", "name": "...", "role": "FAN|ADMIN" } }`
- Errors: `400 validation_error`, `401 invalid_credentials`

#### `GET /api/matches`
Returns all matches with server-computed scoreboards.

```json
{
  "matches": [
    {
      "id": "demo",
      "teamOne": "Mumbai Strikers",
      "teamTwo": "Bangalore Royals",
      "totalOvers": 20,
      "currentCycle": 1,
      "lastSeq": 42,
      "scoreboard": {
        "cycle": 1,
        "innings": 1,
        "battingTeam": "Mumbai Strikers",
        "bowlingTeam": "Bangalore Royals",
        "runs": 64,
        "wickets": 2,
        "legalBalls": 38,
        "overs": "6.2",
        "totalOvers": 20,
        "runRate": 10.11,
        "target": null,
        "requiredRunRate": null,
        "runsRequired": null,
        "ballsRemaining": 82,
        "striker": "Aarav Mehta",
        "nonStriker": "Dev Patel",
        "bowler": "Varun Iyer",
        "status": "LIVE",
        "result": null,
        "lastSeq": 42,
        "firstInnings": null,
        "secondInnings": null,
        "currentOverNo": 6,
        "currentOverStarted": true
      }
    }
  ]
}
```

#### `GET /api/matches/{id}/balls?since=<seq>`
Returns **all** deliveries for match `{id}` with `seq > since`, ordered by `seq ASC`.

- Query param: `since` (integer, default `0`, must be `>= 0`)
- Response (`200 OK`):

```json
{
  "balls": [
    {
      "seq": 1,
      "cycle": 1,
      "innings": 1,
      "over": 0,
      "ballInOver": 1,
      "overDisplay": "0.1",
      "batter": "Rohan Sharma",
      "nonStriker": "Aarav Mehta",
      "bowler": "Mohammed Das",
      "runs": 4,
      "extras": 0,
      "extraType": null,
      "isLegal": true,
      "isWicket": false,
      "wicketType": null,
      "dismissedPlayer": null,
      "commentary": "FOUR! Rohan Sharma cracks it to the boundary.",
      "createdAt": "2026-12-22T07:45:00Z"
    }
  ]
}
```

- Errors: `400 bad_request` (negative or non-numeric `since`), `404 not_found` (unknown match id)

#### `GET /api/matches/{id}/summaries?cycle=<n>`
Public innings recaps for match `{id}` (most recent 2 summaries by default, or filtered to `?cycle=<n>`).

- Response (`200 OK`): `{ "matchId": "demo", "summaries": [{ "id": 1, "matchId": "demo", "cycle": 1, "innings": 1, "battingTeam": "Mumbai Strikers", "bowlingTeam": "Bangalore Royals", "runs": 142, "wickets": 6, "overs": "20.0", "summary": "...", "highlights": ["...", "...", "..."], "source": "GEMINI|TEMPLATE", "createdAt": "..." }] }`
- Also pushed live on `/ws` as `{ "type": "innings_summary", "matchId": "demo", "summary": { ... } }`.
- Errors: `400 bad_request` (invalid `cycle`), `404 not_found`

#### `WS /ws?matchId=<id>&since=<seq>`
Public Spring native WebSocket stream for live and replayed deliveries.

- Query params: `matchId` (required, must exist), `since` (optional integer, default `0`, must be `>= 0`)
- Handshake errors: `400` (missing `matchId` or invalid/negative `since`), `404` (unknown `matchId`)
- Message format (one JSON text frame per committed ball):

```json
{
  "type": "ball",
  "matchId": "demo",
  "seq": 42,
  "cycle": 1,
  "innings": 1,
  "over": 6,
  "ballInOver": 2,
  "overDisplay": "6.2",
  "batter": "Aarav Mehta",
  "nonStriker": "Dev Patel",
  "bowler": "Varun Iyer",
  "runs": 4,
  "extras": 0,
  "extraType": null,
  "isLegal": true,
  "isWicket": false,
  "wicketType": null,
  "dismissedPlayer": null,
  "commentary": "FOUR! ...",
  "createdAt": "2026-12-24T15:48:30Z"
}
```

- Guarantees: emitted only after database commit (`TransactionSynchronization.afterCommit`); reconnects replay all balls with `seq > since` in order before live balls with zero gaps or duplicates even if balls are bowled during replay.
- Live AI update frames (non-replayable; do not affect ball `seq` handoff):
  - `{ "type": "commentary", "matchId": "demo", "ballSeq": 42, "commentary": "...", "aiGenerated": true }`
  - `{ "type": "innings_summary", "matchId": "demo", "summary": { ... } }`
- Slow/dead client protection: per-session bounded queues (`WS_MAX_QUEUE_MESSAGES`, `WS_MAX_QUEUE_BYTES`, `WS_MAX_PENDING_LIVE_MESSAGES`), transport limits (`WS_SEND_TIME_LIMIT_MS`, `WS_BUFFER_SIZE_LIMIT_BYTES`), virtual-thread per-session drains, raw-session close on stall/overflow, and immediate cleanup on close/error.

#### `GET /api/matches/{id}/chat?limit=<n>`
Public recent fan chat history for match `{id}`, returned oldest-first (`created_at ASC, id ASC`).

- Query param: `limit` (optional integer, default `50`, min `1`, max `100`)
- Response (`200 OK`): `{ "matchId": "demo", "messages": [{ "id": 1, "matchId": "demo", "userId": 2, "senderName": "Bob", "text": "What a six!", "createdAt": "..." }] }` (emails are never exposed)
- Errors: `400 bad_request`, `404 not_found`

#### `WS /ws/chat?matchId=<id>`
Separate public WebSocket stream for live fan chat messages (completely isolated from `/ws`).

- Query param: `matchId` (required, must exist; `400` if missing, `404` if unknown)
- Message format: `{ "type": "chat", "id": 1, "matchId": "demo", "userId": 2, "senderName": "Bob", "text": "What a six!", "createdAt": "..." }`
- Broadcast only after database commit (`TransactionSynchronization.afterCommit()`); rejected/abusive messages are never stored or broadcast.

#### `GET /api/matches/{id}/leaderboard?cycle=<n>`
Public live prediction leaderboard for match `{id}` (all cycles by default, or filtered to `?cycle=<n>`).

- Response (`200 OK`): `{ "matchId": "demo", "currentCycle": 1, "cycleFilter": null, "totalScoredPredictions": 6, "entries": [{ "rank": 1, "userId": 2, "name": "Bob", "points": 13, "predictionsScored": 2, "exactHits": 1, "neighbourHits": 1 }] }`
- Ranking: sorted by `points DESC`, `exactHits DESC`, `userId ASC`; ties share the same competition rank (`1, 1, 3`). Emails are never exposed.
- Errors: `400 bad_request` (invalid `cycle`), `404 not_found` (unknown match id)

### Authenticated Endpoints (FAN or ADMIN)

#### `POST /api/matches/{id}/ask`
Requires `Authorization: Bearer <JWT>`. Answers questions strictly using stats computed from the database.

- Request: `{ "question": "string (1-250 chars)" }`
- Response (`200 OK`): `{ "answer": "..." }`
- Rate limit: `5` questions per `60` seconds per user (`429 rate_limited` + `Retry-After`, checked before calling Gemini).
- Grounding: Gemini may only select an allowlisted query enum (`MatchStatQuery`) and word the final answer from computed DB facts. Any answer containing a number not present in the computed facts is rejected and replaced by the exact template answer. Out-of-scope questions and prompt injections are refused. Common questions work offline via `LocalQuestionRouter` when Gemini is unavailable.
- Errors: `400 validation_error` / `bad_request`, `401 unauthorized`, `404 not_found`, `429 rate_limited`

#### `POST /api/matches/{id}/chat`
Requires `Authorization: Bearer <JWT>`. Posts a fan chat message after rate limiting and content moderation.

- Request: `{ "text": "string (1-500 chars)" }`
- Response (`201 Created`): `{ "id": 1, "matchId": "demo", "userId": 2, "senderName": "Bob", "text": "What a six!", "createdAt": "..." }`
- Rate limit: `5` messages per `10` seconds per user (atomic sliding window via `ConcurrentHashMap.compute`; checked before calling AI moderation). Exceeding returns `429 rate_limited` with `Retry-After` header.
- Moderation: uses Gemini API (`GEMINI_API_KEY`, default model `gemini-3.5-flash-lite`, short `2500ms` timeout, structured JSON output, prompt-injection-safe data wrapping via `system_instruction`) for English, Hindi, and Hinglish. Falls back to the local multilingual blocklist if unconfigured, timed out, quota-limited (`429`), or unparseable.
- Errors: `400 validation_error` / `bad_request`, `401 unauthorized`, `404 not_found`, `422 moderation_rejected` (never stored or shown), `429 rate_limited`

#### `POST /api/matches/{id}/predictions`
Requires `Authorization: Bearer <JWT>`. Submits a run-total bucket prediction for an unstarted over in the match's current cycle.

- Request: `{ "innings": 1, "over": 0, "bucket": "0-5" | "6-10" | "11+" }` (`over` is 0-based, matching `ball.over`)
- Response (`201 Created`): `{ "id": 12, "matchId": "demo", "cycle": 1, "innings": 1, "over": 0, "bucket": "6-10", "points": null, "actualRuns": null, "actualBucket": null, "status": "PENDING", "createdAt": "...", "scoredAt": null }`
- Rules: locks atomically with the ball simulator (first ball of an over, including wides/no-balls, locks it). Scoring is done once asynchronously after the over finishes (or if an innings ends mid-over): `10` exact, `3` neighbouring (`0-5` ↔ `6-10` ↔ `11+`), `0` opposite.
- Errors: `400 validation_error` / `bad_request`, `401 unauthorized`, `404 not_found`, `409 over_locked` (over started/finished or cycle completed), `409 prediction_exists` (duplicate per fan/match/cycle/innings/over via DB unique constraint)

#### `GET /api/matches/{id}/predictions?allCycles=<bool>`
Requires `Authorization: Bearer <JWT>`. Returns the logged-in user's predictions for the current cycle (or all cycles when `allCycles=true`).

- Response (`200 OK`): `{ "matchId": "demo", "currentCycle": 1, "predictions": [...] }`
- Errors: `401 unauthorized`, `404 not_found`

### Admin-Only Endpoints

#### `POST /api/matches/{id}/simulate`
Requires `Authorization: Bearer <ADMIN_JWT>`. Manually triggers and saves one simulated delivery for `{id}`.

- Response (`200 OK`): `{ "status": "accepted", "matchId": "demo", "message": "Simulated delivery #43 ...", "ball": { ... } }`
- Errors: `401 unauthorized` (missing/invalid JWT), `403 forbidden` (`FAN` role), `404 not_found` (unknown match id)

---

## Done So Far

1. **Skeleton & DB (`c4e8238`)** — Spring Boot 4.2.1 + Java 25, React/Vite/Tailwind frontend, PostgreSQL 17 Docker Compose, `V1__init.sql` (`users`, `matches`, `balls`, `predictions`, `chat_messages`), `GET /api/health`.
2. **Auth & Roles (`12d4da2`)** — JWT HS256 auth, signup/login, BCrypt passwords, idempotent admin seeder, role-protected `POST /api/matches/{id}/simulate`, auth UI, integration tests.
3. **Ball Simulator & Scoreboard (Step 8)** —
   - Added Flyway migration `V2__ball_simulator.sql` (without modifying `V1`).
   - Built pure `CricketMatchEngine` covering legal vs illegal balls, wides/no-balls/byes/leg-byes, strike rotation, run-outs, dismissed player tracking, 10 wickets / chased target completion, innings break, cycle rollover, and exact restart replay.
   - Added `BallSimulatorService` + `BallSimulatorScheduler` for match `demo` (every 2.5s) with per-match locking, monotonic `matches.last_seq`, and automatic retention pruning (`SIMULATOR_RETAIN_CYCLES`, default `5`).
   - Added public `GET /api/matches` and `GET /api/matches/{id}/balls?since=<seq>`; kept `POST /api/matches/{id}/simulate` ADMIN-only and wired it to advance one delivery.
   - Built mobile-first scoreboard and polling ball-by-ball feed (`MatchCenter.tsx`) with loading, empty, and error states, plus optional sign-in modal and admin simulate control.
   - Added unit tests (`CricketMatchEngineTest`) and integration tests (`MatchApiAndSimulatorIntegrationTest`).
4. **Live WebSocket Transport (Step 9)** —
   - Added `spring-boot-starter-websocket` and permitted public `GET /ws` in `SecurityConfig`.
   - Built `BallWebSocketHandshakeInterceptor`, `BallWebSocketHandler`, `BallWebSocketConfig`, `AppWebSocketProperties`, and `BallWebSocketHub` on `/ws?matchId=<id>&since=<seq>`.
   - Broadcasts `"type":"ball"` JSON messages (with integer `seq`) strictly after DB commit via `TransactionSynchronization.afterCommit()` while holding the per-match simulator lock for strict publish ordering.
   - Implemented race-free replay-to-live handoff: register in `REPLAYING` mode → query missed balls (`seq > since`) → atomically enqueue replay + sorted buffered live balls with `seq > lastEnqueuedSeq` → switch to `LIVE`.
   - Isolated slow/dead clients using virtual-thread per-session drains, `ConcurrentWebSocketSessionDecorator`, per-session queue/byte/time limits, and direct raw-session closing + map cleanup on stall/overflow/disconnect.
   - Replaced frontend polling in `MatchCenter.tsx` with WebSocket streaming, `lastSeq` tracking across reconnects, exponential backoff with jitter, connection status badge (`Live`, `Connecting…`, `Reconnecting…`, `Disconnected` + manual reconnect), debounced scoreboard refresh on incoming balls, and Vite `/ws` proxy (`ws: true`).
   - Added `BallWebSocketIntegrationTest` (ordering, replay, deterministic race during replay, rollback never broadcasts, handshake validation, session cleanup) and `BallWebSocketHubTest` (slow/failing client isolation and queue overflow eviction). All 25 backend tests pass.
   - Added zero-dependency 50-client load test script `scripts/ws-load-test.mjs` and verified locally:
     - Backend (`ws://localhost:8080/ws`, 50 clients, 10 reconnecting mid-run, 16s): `50/50` connected, `300` msgs (`223..228`), `0` missed, `0` duplicates, `0` out-of-order, delay `min=20.0ms avg=29.2ms p50=24.0ms p95=55.0ms max=55.0ms`, fan-out spread `avg=2.5ms max=4.0ms`.
     - Vite proxy (`ws://localhost:5173/ws`, 5 clients, 2 reconnecting mid-run, 8s): `5/5` connected, `15` msgs (`230..232`), `0` missed, `0` duplicates, `0` out-of-order, delay `min=17.0ms avg=18.1ms max=19.0ms`.
5. **Render & Supabase Deployment Prep (Step 10)** —
   - Added multi-stage `Dockerfile` (builds React via `node:24-alpine`, bundles `dist` into Spring Boot `static/` via `eclipse-temurin:25-jdk`, runs non-root on `eclipse-temurin:25-jre-alpine` with low-memory JVM flags for 512 MB containers) and `.dockerignore` (excludes `.env`, `node_modules`, `target`, `.git`).
   - Updated `application.yml` to honor `PORT` (`${PORT:8080}`), enable `forward-headers-strategy: framework`, bound Tomcat threads (`25` max / `2` min-spare), configure a small Hikari pool (`DB_POOL_MAX=5`, `DB_POOL_MIN_IDLE=1`), support `DB_SSLMODE` (default `prefer`, `require` for Supabase), and remove hardcoded `DB_PASSWORD` fallback.
   - Permitted public `GET` access to bundled static frontend assets (`/`, `/index.html`, `/assets/**`, icons/fonts/manifest) in `SecurityConfig.java` while keeping all API protections unchanged.
   - Verified locally under `--memory=512m` with `PORT=18080` against isolated PostgreSQL 17: started in ~7.5s, `~268 MiB / 512 MiB` RAM, `5` JDBC connections, `/` and `/assets/*` served `200`, `ADMIN` login/simulate `200`, unauthorized routes `401`, `/ws` (15 clients, 5 reconnecting) `0` missed / `0` duplicates / `0` out-of-order, and confirmed `sslmode=require` is strictly enforced (not downgraded).
6. **Predictions & Leaderboard (Step 11)** —
   - Added Flyway migration `V3__predictions.sql` (`actual_runs`, `actual_bucket`, `scored_at`, bucket `CHECK` constraints, partial index for scored leaderboard queries) without touching `V1` or `V2`.
   - Extracted shared `MatchLockRegistry` and added pessimistic `matches` row locking (`findByIdForUpdate`) so `POST /api/matches/{id}/predictions` and `BallSimulatorService` lock overs atomically — even a wide or no-ball on the first delivery immediately locks that over.
   - Enforced one prediction per fan per over per cycle via `uq_predictions_user_match_cycle_innings_over`, translating `DataIntegrityViolationException` to `409 prediction_exists`.
   - Added `PredictionBucket` (`0-5`, `6-10`, `11+`), `Prediction`, `PredictionRepository`, `PredictionService`, `PredictionController`, and `OverScoringService`. Scoring runs **asynchronously on a virtual thread after** the ball commit and `webSocketHub.publishBall(...)`, keeping ball broadcasts fast and `/ws` frames pure.
   - Scores once (`WHERE points IS NULL`) when an over finishes or an innings ends mid-over: `10` exact, `3` neighbouring (`0-5` ↔ `6-10` ↔ `11+`), `0` opposite.
   - Added public `GET /api/matches/{id}/leaderboard` (competition ranking, match or `?cycle=<n>` scope, no email leakage) and authenticated `GET /api/matches/{id}/predictions`.
   - Exposed `currentOverNo` and `currentOverStarted` on `ScoreboardResponse` so the UI knows the exact open/locked over on initial load and after wides/no-balls.
   - Built mobile-first `PredictionsPanel.tsx` with open, locked, loading, empty, and error states, sign-in prompt when logged out, personal pick history, and live leaderboard updates triggered on over/status changes (plus a gentle 10s fallback refresh).
   - Updated `README.md` with new endpoints and explicit definition of "next" bucket = neighbouring bucket.
   - Added `PredictionBucketTest` (3 unit tests) and `PredictionIntegrationTest` (9 integration tests covering auth, validation, double submit, concurrent double submit, wide locking, atomic lock race with simulator, exact/neighbour/miss & single-score idempotency, mid-over innings end, async auto-scoring, tie-aware leaderboard & cycle filter).
   - Verified: `38/38` backend tests pass (`0` failures, `0` errors) and frontend `tsc -b && vite build` succeeds.
7. **Fan Chat with AI Moderation & Rate Limiting (Step 12)** —
   - Reused existing `chat_messages` table from `V1__init.sql` (no new migration needed; `V1`, `V2`, `V3` untouched).
   - Added `AppChatProperties`, `ChatMessage`, `ChatMessageRepository`, `ChatDtos`, `ChatService`, and `ChatController` exposing public `GET /api/matches/{id}/chat?limit=<n>` (oldest-first) and authenticated `POST /api/matches/{id}/chat` (`{text}`, 1–500 chars).
   - Implemented atomic per-user sliding-window `ChatRateLimiter` (`5` messages / `10s`, `ConcurrentHashMap.compute`, `429 rate_limited` + `Retry-After` header, periodic idle eviction). Runs before moderation to protect API quota.
   - Added `GeminiModerationClient` + `HttpGeminiModerationClient` (uses `GEMINI_API_KEY` via `x-goog-api-key` header, default model `gemini-3.5-flash-lite` per official free-tier docs, `2500ms` timeout, `system_instruction` + JSON-encoded `{"message": ...}` data wrapper to resist prompt injection, structured JSON schema output, safety block handling).
   - Added `ChatModerationService` + `LocalChatBlocklist` (English, Hindi Devanagari, and Hinglish with leetspeak/repeated-char normalization and cricket praise false-positive guard). Transparent fallback when Gemini is unset, times out, hits quota, or errors. Rejected messages return `422 moderation_rejected` and are never stored or broadcast.
   - Registered a completely separate `/ws/chat` endpoint (`ChatWebSocketConfig`, `ChatWebSocketHandshakeInterceptor`, `ChatWebSocketHandler`, `ChatWebSocketHub`) with post-commit broadcast and bounded per-session queues — **zero changes** to the ball socket (`ws/*`).
   - Permitted public `GET /api/matches/*/chat` and `GET /ws/chat` in `SecurityConfig.java`; mapped `429`/`422` in `ApiExceptionHandler.java`; documented env vars in `.env.example` and `README.md`.
   - Built mobile-first `FanChatPanel.tsx` (integrated into `MatchCenter.tsx`) with history loading, live `/ws/chat` streaming with backoff reconnect, loading/empty/error states, sign-in prompt when logged out, character counter, Enter-to-send, moderation/rate-limit feedback, and safe React text rendering.
   - Added mocked-AI tests: `ChatRateLimiterTest` (2), `LocalChatBlocklistTest` (2), `ChatModerationServiceTest` (3), `HttpGeminiModerationClientTest` (3), and `ChatIntegrationTest` (6) covering auth, validation, persistence, `/ws/chat` isolation from `/ws`, `422` non-persistence, Gemini quota fallback, concurrent burst rate limiting, and handshake validation.
   - Verified: `54/54` backend tests pass (`0` failures, `0` errors) and frontend `tsc -b && vite build` succeeds.
8. **AI Features: Grounded Commentary, Ask & Innings Summaries (Step 13)** —
   - Added Flyway migration `V4__innings_summaries.sql` (`innings_summaries` table with unique `(match_id, cycle, innings)` constraint) without modifying `V1`–`V3`.
   - Added `AppAiProperties`, `GeminiTextClient`, `HttpGeminiTextClient` (header `x-goog-api-key`, `system_instruction` + JSON data wrapper, strict timeout, HTTP 429/safety handling), `AiCallBudget` (free-tier RPM + min-interval non-blocking limiter), `AiAskRateLimiter` (atomic per-user sliding window), and `NumberGrounder` (strict numeric verification including comma-grouped numbers, decimals, attached units, and Unicode digits).
   - Added `CommentaryUpgradeService` wired after commit in `BallSimulatorService` (virtual thread, never delays ball broadcast, saves template immediately, calls Gemini ONLY when viewers are connected and budget allows, sends only that single ball's data, rejects invented numbers, updates DB and broadcasts `type: "commentary"` with `ballSeq`).
   - Added `MatchStatQuery` allowlist enum, `LocalQuestionRouter` (offline fallback for common questions + unsupported/injection refusal), `MatchStatsService` (all stats computed strictly from DB), `MatchAskService`, and `POST /api/matches/{id}/ask` returning `{"answer":"..."}` (auth required, rate limited, strict grounding check with template fallback).
   - Added `InningsSummary`, `InningsSummaryRepository`, `InningsSummaryService` (async generation when an innings finishes, idempotent per `(matchId, cycle, innings)`, 3 highlights, strict grounding with `TEMPLATE` fallback, pushed over `/ws` as `type: "innings_summary"`), and public `GET /api/matches/{id}/summaries`.
   - Extended `BallWebSocketHub` with `publishCommentary` and `publishInningsSummary` via `onLiveUpdate` without touching ball replay `seq` guarantees.
   - Built mobile-first `InningsSummaryCard.tsx` and `AskMatchPanel.tsx` with loading, empty, error, rate-limit, and sign-in states; wired live `commentary` (with subtle `AI` badge) and `innings_summary` WS updates in `MatchCenter.tsx`.
   - Added 17 mocked-AI tests: `NumberGrounderTest` (3), `AiCallBudgetTest` (1), `LocalQuestionRouterTest` (2), `CommentaryUpgradeServiceTest` (4), `HttpGeminiTextClientTest` (2), and `AiIntegrationTest` (5) covering auth, rate limiting, invented numbers, prompt injection, offline fallback, unanswerable refusals, viewer-gated WS commentary upgrades, and grounded innings summaries.
   - Verified: `71/71` backend tests pass (`0` failures, `0` errors) and frontend `tsc -b && vite build` succeeds.
9. **Innings Summary Backfill & Batched AI Commentary (Fix Pack)** —
   - **Innings summary backfill (live bug: cycle 9 innings 1 missing after mid-match deploy):**
     - Cause: `InningsSummaryService.generateInningsSummaryAsync` only ran on the single simulator tick when an innings ended. After deploying Step 13 (`V4__innings_summaries.sql`) mid-match when cycle 9 was already in innings 2, neither startup nor `GET /api/matches/{id}/summaries` backfilled finished innings missing a summary row.
     - Fixed: added `InningsSummaryBackfillRunner` (async startup backfill) and synchronous `ensureMissingSummaries` inside `GET /api/matches/{id}/summaries`, guarded by a leak-free per-`(matchId, cycle, innings)` lock + `uq_innings_summaries_match_cycle_innings` so each finished innings is generated **once only** (falling back to `TEMPLATE` if AI is unconfigured, fails, or produces ungrounded numbers). Removed `@Transactional(readOnly = true)` from `getSummaries` so generation executes in a clean read-write transaction.
     - Also scoped `MatchStatsService.computeInningsFacts` replay to `b.getInnings() <= innings`, upgraded Gemini summary failure logs to `WARN`, and stopped `InningsSummaryCard.tsx` from clearing displayed summaries on `currentCycle` change.
   - **Batched AI commentary per `seq` (M6a):**
     - Replaced per-ball Gemini calls with a non-blocking per-match pending queue drained every `AI_COMMENTARY_BATCH_INTERVAL_MS` (default `12000ms` = 5 calls/min, max `AI_COMMENTARY_MAX_BATCH_SIZE=12`) into **one** structured JSON Gemini call returning `{"lines":[{"seq":...,"commentary":"..."}]}`.
     - Enforced strict per-ball isolation: `seq` is excluded from `allowedNumbers`, and every line is grounded strictly against **its own ball's** data (rejecting cross-ball leaks, `seq` leaks, and invented numbers while still applying valid lines in the same batch).
     - Kept template commentary as fallback, never blocks ball broadcasts, skips queueing and clears pending queues when no viewers are connected, and added a rolling 24-hour daily budget cap (`AI_COMMENTARY_MAX_RPD`, default `350`) alongside `AI_COMMENTARY_MAX_RPM` (default `5`) and `AI_COMMENTARY_MIN_INTERVAL_MS` (default `10000`) to reserve quota for `/ask`, chat moderation, and innings summaries.
   - Added unit & integration tests (`AiCallBudgetTest`, `CommentaryUpgradeServiceTest`, `AiIntegrationTest`): `75/75` backend tests pass (`BallWebSocketHubTest` hit one transient timing flake in the first full run and passed `2/2` on immediate re-run), and frontend `tsc -b && vite build` succeeds.
10. **Bonus: PWA Offline Mode & Voice "Ask the match"** —
    - **PWA (`manifest.webmanifest`, icons, service worker, offline snapshot):**
      - Added `frontend/public/manifest.webmanifest`, `frontend/public/favicon.svg`, and generated PNG icons (`icon-192.png`, `icon-512.png`, `icon-maskable-512.png`, `apple-touch-icon.png`) under `frontend/public/icons/`, wired in `frontend/index.html`.
      - Added strict-allowlist `frontend/public/sw.js` that caches only the app shell, static assets, and public `GET /api/matches` + `GET /api/matches/{id}/balls` (never caches login/auth, chat, predictions, leaderboard, ask, admin simulate, health, summaries, WebSockets, non-GET requests, or requests with `Authorization` headers). Marks offline fallback API responses with `X-Krikbuzz-Offline-Cache: true`.
      - Added zero-dependency `frontend/scripts/version-sw.mjs` wired into `frontend/package.json` `build` script to stamp `dist/sw.js` with a 12-char SHA-256 hash of the built bundle so every deploy creates fresh `krikbuzz-static-<hash>` / `krikbuzz-data-<hash>` caches and purges older `krikbuzz-*` caches on activation.
      - Added `frontend/src/utils/registerServiceWorker.ts` (production-only registration with `updateViaCache: 'none'`, checks for updates on `online` and tab visibility) and `frontend/src/utils/offlineSnapshot.ts` (stores strictly public match + up to 50 recent balls + `updatedAt` in `localStorage`).
      - Updated `MatchCenter.tsx` and `client.ts` (`fetchMatchesWithMeta`) to display the last scorecard and recent balls offline with an `"Offline, last updated <time>"` banner, `Offline` status pill, and automatic live recovery when back online.
      - Updated `SecurityConfig.java` to permit public `GET` access to `/sw.js` and `/icons/**`, and added `PwaStaticHeaderFilter.java` (`Cache-Control: no-cache, no-store, must-revalidate` + `Service-Worker-Allowed: /` on `/sw.js`; `no-cache` on `/`, `/index.html`, `/manifest.webmanifest`).
    - **Voice "Ask the match":**
      - Added typed helper `frontend/src/utils/speechRecognition.ts` wrapping `SpeechRecognition` / `webkitSpeechRecognition` with user-friendly error mapping (denied permission, missing mic, no speech, network).
      - Added a mic button in `AskMatchPanel.tsx` that fills the question box with live speech transcript (without auto-submitting), hides completely when unsupported by the browser, toggles cleanly with pulsing state + `aria-pressed`/`aria-live`, handles denied permissions inline, and aborts cleanly on unmount.
    - **Verification:**
      - Added `PwaSecurityAndHeadersTest` (3 tests confirming public access to PWA paths, cache-revalidation headers, and protected endpoint guards).
      - Full backend Maven suite: `92/92` tests pass (`0` failures, `0` errors).
      - Frontend `npm run build` (`tsc -b && vite build && node scripts/version-sw.mjs`): succeeded, stamped `dist/sw.js` with `516c1174c4c2`.
      - Simulated Service Worker verification (`manifest.webmanifest`, icon existence, old cache deletion, allowlist/denylist rules, `Authorization`/`Set-Cookie`/`no-store` bypass, and offline fallback header): all assertions passed.
11. **Bonus: Wicket Web Push Notifications** —
    - Added Flyway migration `V5__push_subscriptions.sql` (`push_subscriptions` table with unique `endpoint` and DB-backed `last_notified_at` cooldown column) without editing `V1`–`V4`.
    - Implemented pure-JDK RFC 8291 (`aes128gcm`) encryption and RFC 8292 (VAPID ES256 JWT) signing in `WebPushCrypto.java` — zero extra dependencies for 512 MB safety.
    - Added strict push service endpoint allowlist and P-256/auth key validation (`PushEndpointValidator.java`) permitting only real push services (`fcm.googleapis.com`, `android.googleapis.com`, `updates.push.services.mozilla.com` / `*.push.services.mozilla.com`, `*.notify.windows.com`, `web.push.apple.com` / `*.push.apple.com`) with `HttpClient.Redirect.NEVER`.
    - Added `PushController` (`GET /api/push/public-key`, `POST`/`DELETE /api/matches/{id}/push-subscriptions`) and `PushNotificationService` wired strictly after commit and after `webSocketHub.publishBall(...)` in `BallSimulatorService`, dispatching asynchronously on virtual threads with paged DB queries, bounded send concurrency (`Semaphore`), atomic DB 1-minute per-device cooldown, and automatic cleanup on HTTP `404`/`410`.
    - Updated `frontend/public/sw.js` with push-route denylist entries and `push` + `notificationclick` handlers without touching existing PWA offline caching rules.
    - Added `frontend/src/utils/webPush.ts` and `frontend/src/components/WicketAlertsButton.tsx` (opt-in/unsubscribe button handling unsupported, denied, unavailable, and offline states) integrated in `MatchCenter.tsx`.
    - Verified: `121/121` backend tests pass (`0` failures, `0` errors), frontend `npm run build` succeeds (`dist/sw.js` stamped `83cf65fd5e30`), and simulated SW check passes.

## Next Steps

1. Production deployment & end-to-end smoke checks on PostgreSQL 17 (including `GEMINI_API_KEY` env var on Render).
