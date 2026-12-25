# Krikbuzz Live — Progress

Tracks project requirements, API contract, completed work, and next steps.

## Requirements Checklist

| ID | Area | Requirement | Status | Notes |
| --- | --- | --- | --- | --- |
| M1 | Foundation | Backend (Spring Boot), Frontend (Vite + React + Tailwind), PostgreSQL 17, Flyway schema (`V1`, `V2`), Docker Compose | Done | `V1__init.sql` untouched; `V2__ball_simulator.sql` added |
| M2 | Auth & Security | Signup (`FAN`), login, BCrypt hashing, HS256 JWT, seeded `ADMIN`, role-guarded `POST /api/matches/{id}/simulate` | Done | Verified by `AuthIntegrationTest` |
| M3 | Simulator | Looping T20 ball simulator for `demo` (1 ball / 2.5s, 2×20 overs, infinite cycles, survives server restart) | Done | State reconstructed from DB cycle balls; `matches.last_seq` persists monotonically |
| M4 | Cricket Rules & Scoreboard | Wides/no-balls not legal balls, byes/leg-byes, strike rotation, run-outs, 10 wickets / chased target end innings, server-computed scoreboard | Done | Pure `CricketMatchEngine` + unit tests |
| M5 | Match API & Feed UI | Public `GET /api/matches` and `GET /api/matches/{id}/balls?since=<seq>`, mobile-first scoreboard & live feed (loading/empty/error states) | Done | Upgraded from polling to WebSocket push with event-driven scoreboard refresh |
| M6 | Live Transport | WebSocket push for deliveries (`/ws?matchId=<id>&since=<seq>`, post-commit broadcast, gap/duplicate-free replay handoff, per-session limits, frontend reconnect with backoff) | Done | Verified by `BallWebSocketIntegrationTest`, `BallWebSocketHubTest`, and 50-client load test (`0` missed, `0` duplicates) |
| M7 | Predictions | Over-by-over user predictions, lock rules, scoring, leaderboard | Next | DB table `predictions` ready in `V1__init.sql` |
| G1 | Live Chat | Match chat messages persisted & broadcast to connected users | Next | DB table `chat_messages` ready in `V1__init.sql` |
| G2 | Ops & Capacity | Keep only recent cycles so a 500 MB database never fills up; health check; env-based config | In Progress | Cycle pruning implemented (`SIMULATOR_RETAIN_CYCLES`, default `5`); Docker + Render/Supabase prep done |
| Bonus | AI Features | AI-generated commentary / insights / win-probability assistant | Next | Not implemented yet |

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
        "secondInnings": null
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
- Slow/dead client protection: per-session bounded queues (`WS_MAX_QUEUE_MESSAGES`, `WS_MAX_QUEUE_BYTES`, `WS_MAX_PENDING_LIVE_MESSAGES`), transport limits (`WS_SEND_TIME_LIMIT_MS`, `WS_BUFFER_SIZE_LIMIT_BYTES`), virtual-thread per-session drains, raw-session close on stall/overflow, and immediate cleanup on close/error.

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

## Next Steps

1. Over predictions (`POST/GET /api/matches/{id}/predictions`), automatic scoring at over end, and leaderboard.
2. Live match chat (`chat_messages` API + UI + moderation/rate limits).
3. Optional AI commentary / match insights.
4. Production deployment & end-to-end smoke checks on PostgreSQL 17.
