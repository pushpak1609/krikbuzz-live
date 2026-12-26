# Architecture — Krikbuzz Live

Krikbuzz Live is a single-container, real-time cricket match centre designed to run comfortably inside a 512 MB RAM container (Render free tier) backed by PostgreSQL 17 (local Docker Compose or Supabase session pooler) and optional Gemini AI (`gemini-3.5-flash-lite`) with deterministic offline fallbacks.

## 1. System Overview

```mermaid
flowchart TB
    Browser["Browser (React + Vite + TypeScript + Tailwind)\nMobile-first down to 360px"]

    subgraph App["Spring Boot 4.2.1 (Java 25, Single Container, <= 512 MB)"]
        Static["Bundled Static Assets\n(/, /index.html, /assets/**)"]
        Rest["REST Controllers\nAuth / Match / Predictions / Chat / AI / Health"]
        Security["SecurityConfig\nHS256 JWT + Role Guards + BCrypt"]
        Sim["BallSimulatorScheduler & Service\n(1 ball / 2.5s, MatchLockRegistry)"]
        Engine["CricketMatchEngine\n(Pure replayable rules)"]
        BallHub["BallWebSocketHub (/ws)\nVirtual-thread per-session drains"]
        ChatHub["ChatWebSocketHub (/ws/chat)\nIsolated broadcast hub"]
        AsyncWork["Virtual-Thread Async Work\nOverScoringService\nCommentaryUpgradeService (batched)\nInningsSummaryService"]
        Limiters["In-Memory Guards\nChatRateLimiter (5/10s)\nAiAskRateLimiter (5/60s)\nAiCallBudget (5 RPM / 350 RPD)"]
    end

    PG[("PostgreSQL 17\nFlyway V1-V4\nHikari pool max=5")]
    Gemini["Gemini API\ngemini-3.5-flash-lite\n(2.5s timeout, optional)"]

    Browser -->|"HTTP GET static"| Static
    Browser -->|"REST /api/* (Bearer JWT)"| Security --> Rest
    Browser <-->|"WS /ws?matchId=...&since=..."| BallHub
    Browser <-->|"WS /ws/chat?matchId=..."| ChatHub

    Sim --> Engine
    Sim -->|"FOR UPDATE + commit"| PG
    Sim -->|"afterCommit()"| BallHub
    Sim -->|"afterCommit() async"| AsyncWork
    Rest --> PG
    Rest --> Limiters
    Rest -->|"afterCommit()"| ChatHub
    AsyncWork --> PG
    AsyncWork -->|"commentary / innings_summary"| BallHub
    Rest -.->|"moderation / ask (fallback if unset/429)"| Gemini
    AsyncWork -.->|"batched commentary / summaries"| Gemini
```

Key structural choices:
- **Single deployable unit:** `Dockerfile` builds the React frontend (`node:24-alpine`), copies `dist/` into Spring Boot `src/main/resources/static`, builds a fat JAR (`eclipse-temurin:25-jdk`), and runs non-root on `eclipse-temurin:25-jre-alpine` with SerialGC and bounded heap (`-XX:MaxRAMPercentage=55.0`).
- **Separate WebSocket hubs:** `/ws` handles authoritative match events (`ball`, `commentary`, `innings_summary`), while `/ws/chat` handles fan chat (`chat`) so a chat spike never delays ball delivery.
- **Post-commit broadcasts:** Both `BallSimulatorService` and `ChatService` publish frames inside `TransactionSynchronization.afterCommit()`, guaranteeing clients never observe rolled-back deliveries or rejected chat messages.

---

## 2. Data Model

Schema is managed strictly by Flyway (`V1__init.sql` → `V4__innings_summaries.sql`) with Hibernate set to `ddl-auto: validate`.

```mermaid
erDiagram
    users ||--o{ predictions : submits
    users ||--o{ chat_messages : sends
    matches ||--o{ balls : contains
    matches ||--o{ predictions : scopes
    matches ||--o{ chat_messages : scopes
    matches ||--o{ innings_summaries : summarizes

    users {
        bigint id PK
        text email UK
        text password_hash
        text name
        text role "FAN | ADMIN"
        timestamptz created_at
    }

    matches {
        text id PK
        int current_cycle
        text team_one
        text team_two
        int total_overs
        int last_seq
        timestamptz created_at
    }

    balls {
        bigint id PK
        text match_id FK
        int seq "UNIQUE(match_id, seq)"
        int cycle
        int innings "1 | 2"
        int over_no "0-based"
        int ball_in_over
        int runs_scored
        int extras
        text extra_type
        bool is_legal_ball
        bool is_wicket
        text wicket_type
        text batsman
        text non_striker
        text bowler
        text dismissed_player
        text commentary
        timestamptz created_at
    }

    predictions {
        bigint id PK
        bigint user_id FK
        text match_id FK
        int cycle
        int innings "1 | 2"
        int over_no "0-based"
        text bucket "0-5 | 6-10 | 11+"
        int points "NULL until scored"
        int actual_runs
        text actual_bucket
        timestamptz created_at
        timestamptz scored_at
    }

    chat_messages {
        bigint id PK
        text match_id FK
        bigint user_id FK "ON DELETE SET NULL"
        text sender_name
        text body
        timestamptz created_at
    }

    innings_summaries {
        bigint id PK
        text match_id FK
        int cycle
        int innings "1 | 2"
        text batting_team
        text bowling_team
        int runs
        int wickets
        text overs
        text summary_text
        text highlight_one
        text highlight_two
        text highlight_three
        text source "GEMINI | TEMPLATE"
        timestamptz created_at
    }
```

Important constraints and retention rules:
- `matches.last_seq` advances monotonically across cycles and restarts; `uq_balls_match_seq` enforces unique `(match_id, seq)` per match.
- `uq_predictions_user_match_cycle_innings_over` guarantees at most one prediction per fan per over per cycle. Partial index `idx_predictions_match_user_points` accelerates leaderboard aggregation over scored rows (`WHERE points IS NOT NULL`).
- `uq_innings_summaries_match_cycle_innings` guarantees each finished innings produces exactly one summary row.
- **Database size protection:** On cycle rollover, `BallSimulatorService` deletes ball rows older than `SIMULATOR_RETAIN_CYCLES` (default `5`), keeping a 500 MB free-tier Postgres database bounded indefinitely.
- **Atomic over locking:** `BallSimulatorService` and `PredictionService` both acquire the per-match JVM lock (`MatchLockRegistry`) and a pessimistic row lock (`SELECT ... FOR UPDATE` on `matches`) so the first ball of an over (including a wide or no-ball) and a fan's prediction submission cannot race.

---

## 3. Reconnect & Replay Flow (`/ws` and `/ws/chat`)

### Live Ball Stream (`/ws?matchId=<id>&since=<seq>`)

The client tracks the highest `seq` applied (`lastSeqRef`). On any disconnect, it applies exponential backoff with jitter (`1s → 2s → 4s → 8s → 15s + 0..300ms`), refreshes the match summary, and reconnects with `since=<lastSeq>`.

```mermaid
sequenceDiagram
    participant C as Browser (MatchCenter)
    participant H as BallWebSocketHub
    participant DB as PostgreSQL

    C->>H: Connect WS /ws?matchId=demo&since=42
    Note over H: Validates matchId & since >= 0 in handshake interceptor
    H->>H: Register session in REPLAYING phase under state.lock
    alt since == state.lastPublishedSeq (live edge)
        H->>H: Fast path: transition straight to LIVE (no DB query)
    else Client is behind (e.g., since=42, live=45)
        H->>DB: Async virtual thread: SELECT balls WHERE seq > 42 ORDER BY seq ASC
        Note over H: Ball 46 commits while DB query runs,<br/>buffered in client.pendingLive
        DB-->>H: Returns [43, 44, 45]
        H->>H: finishReplay(): enqueue [43,44,45], sort pendingLive [46],<br/>drop any seq <= lastEnqueuedSeq, switch to LIVE
        H-->>C: Send frames 43, 44, 45, 46 in strict order
    end
    Note over H,C: Slow/dead clients isolated by bounded sendQueue<br/>(2048 msgs / 2 MB) & sendTimeLimitMs (2000ms),<br/>raw session closed directly on stall/overflow.
```

What this guarantees:
- **Zero gaps and zero duplicates** even when deliveries commit mid-replay.
- **No replay blast on cold live-edge connects** (`since == lastPublishedSeq` skips the DB completely).
- **Reset resilience:** If the database is wiped and `selected.lastSeq < lastSeqRef`, the frontend resets `lastSeq` to `0` and clears stale balls.
- **Non-replayable AI frames:** `type: "commentary"` and `type: "innings_summary"` only push to `LIVE` sessions and never mutate `lastEnqueuedSeq`.

### Fan Chat Stream (`/ws/chat?matchId=<id>`)

Chat reconnects with the same exponential backoff + jitter: on reconnect the client fetches `GET /api/matches/{id}/chat?limit=50`, opens `WS /ws/chat?matchId=<id>`, and merges both sources client-side in a `Map<id, ChatMessage>` sorted by `id` ascending (capped at 100 displayed messages).

---

## 4. AI Grounding & Safety

Gemini is treated strictly as an **untrusted wording/classification layer**, never as a source of truth for numbers or match state. Every AI feature degrades cleanly when `GEMINI_API_KEY` is unset, times out (`2500ms`), returns HTTP `429`/`5xx`, or fails schema validation.

| Feature | How AI is used | Grounding & Prompt-Injection Guard | Fallback |
| --- | --- | --- | --- |
| **Batched Commentary** (`CommentaryUpgradeService`) | One structured JSON call every `12s` for up to `12` pending balls (`{"lines":[{"seq":...,"commentary":"..."}]}`). Viewer-gated: nothing queues if 0 clients are connected. | `system_instruction` + JSON data wrapper. `seq` is excluded from `allowedNumbers`. Each line is checked by `NumberGrounder` **only against its own ball's fields** (rejects cross-ball leaks, `seq` leaks, invented speeds/distances/totals). | Saved deterministic template commentary remains untouched. |
| **Ask Match AI** (`POST /api/matches/{id}/ask`) | Rate-limited (`5 / 60s` per user) before calling Gemini. Gemini classifies intent into the allowlisted `MatchStatQuery` enum and optionally words the final 1–2 sentence answer. | All numbers are computed from PostgreSQL by `MatchStatsService`. Out-of-scope questions and prompt injections are refused. Any LLM answer containing a number not present in `facts.allowedNumbers()` is discarded by `NumberGrounder`. | `LocalQuestionRouter` answers common questions offline using exact DB templates. |
| **Innings Summaries** (`InningsSummaryService`) | Triggered asynchronously once an innings ends (and backfilled on startup / `GET /summaries` if missing). Produces 1–2 sentence recap + exactly 3 highlights. | Per-`(matchId, cycle, innings)` lock + DB unique constraint prevent duplicate calls. All numbers in summary and all 3 highlights must pass `NumberGrounder` against DB-computed innings facts. | Deterministic `TEMPLATE` summary with 3 key stat highlights (`source: "TEMPLATE"`). |
| **Fan Chat Moderation** (`ChatModerationService`) | Rate-limited (`5 / 10s` per user, atomic `ConcurrentHashMap.compute`) before calling Gemini. Evaluates English, Hindi, and Hinglish messages for abuse. | `system_instruction` + JSON-encoded `{"message": ...}` wrapper; structured JSON verdict. Rejected messages return `422` and are never persisted or broadcast. | `LocalChatBlocklist` (English, Hindi Devanagari, Hinglish, leetspeak/repeated-char normalization, cricket praise guard). |

`NumberGrounder` normalizes Unicode digits (e.g., Devanagari/fullwidth) to ASCII, handles comma-grouped numbers, decimals, slash scores (`142/6`), and attached units, ensuring invented numbers cannot slip past formatting tricks.

---

## 5. Multi-Instance WebSocket Relay (Optional, Local Demo Only)

The production Render deployment runs as a single container without `REDIS_URL`. For local horizontal fan-out testing (`docker compose --profile scale up -d --build`), setting `REDIS_URL` switches `WsEventRelay` from `NoOpWsEventRelay` to `RedisWsEventRelay` (direct Lettuce `lettuce-core` dependency — zero Spring Data Redis auto-configuration side effects when `REDIS_URL` is unset).

```mermaid
flowchart LR
    C1["Clients (25 WS)"] <--> A1["app-1 (:8081)\nSIMULATOR_ENABLED=true\nINSTANCE_ID=app-1"]
    C2["Clients (25 WS)"] <--> A2["app-2 (:8082)\nSIMULATOR_ENABLED=false\nINSTANCE_ID=app-2"]
    A1 <-->|"publish/subscribe\nmatch-events & chat-events"| R[("Redis 7 (ephemeral pub/sub)")]
    A2 <-->|"publish/subscribe\nmatch-events & chat-events"| R
    A1 -->|"authoritative writes & catch-up"| PG[("PostgreSQL 17")]
    A2 -->|"chat/pred writes & catch-up"| PG
```

Key design details:
- **Single simulator owner:** Only `app-1` runs `BallSimulatorScheduler` (`SIMULATOR_ENABLED=true`). `app-2` sets `SIMULATOR_ENABLED=false` so ticks are never duplicated.
- **Channel isolation & self-echo filtering:** Separate Redis pub/sub channels (`<prefix>:match-events` for `ball`, `commentary`, `innings_summary`, and `presence`; `<prefix>:chat-events` for `chat`) are consumed on dedicated single-thread FIFO executors so chat bursts never stall or reorder ball frames. Every envelope includes `sourceInstanceId` so the publishing instance ignores its own echo after delivering locally first.
- **Remote viewer presence:** Instances publish lightweight viewer presence heartbeats (on 0↔1 transitions and every 5s while viewers exist, expiring after 15s TTL) so `app-1` still runs viewer-gated AI commentary and innings summaries even if all viewers are connected to `app-2`.
- **Gap/outage resilience:** Lettuce uses `autoReconnect(true)` with `DisconnectedBehavior.REJECT_COMMANDS` so Redis outages never block commits, simulator ticks, or local WebSocket delivery. On a detected ball sequence gap (`seq > lastPublishedSeq + 1`) or after Redis reconnects, instances re-subscribe idempotently and catch up missed balls, chat messages (overlap window + bounded 500-ID dedup set), and recent innings summaries directly from PostgreSQL with zero gaps and zero duplicates.
- **Verified locally (50 clients split 25/25 across `:8081` & `:8082`, 10 mid-run reconnects):** `50/50` connected, `400` messages (`27133..27140`), `0` gaps, `0` missed, `0` duplicates, `0` out-of-order, steady-state delay `avg=20.5ms p95=26.0ms`, cross-instance fan-out spread `avg=7.5ms max=17.0ms`. Stopping and restarting Redis mid-stream kept `app-1` live and caught `app-2` up on all missed balls (`27152..27162`) and chat (`[1, 2, 3, 4]`) with `0` gaps and `0` duplicates. Both containers stayed around `~310–317 MiB / 512 MiB` RAM (Redis `~5.3 MiB`).

---

## 6. Key Trade-offs

- **In-memory WebSocket hubs by default, opt-in Redis pub/sub for multi-instance demo:** Keeps the single-container Render deployment zero-dependency and inside 512 MB RAM while enabling `REDIS_URL`-gated horizontal fan-out across 2+ instances locally with zero code changes to clients.
- **Direct `lettuce-core` over `spring-boot-starter-data-redis`:** Avoids Spring Boot Redis auto-configuration and health checks attempting to connect to `localhost:6379` when `REDIS_URL` is unset, keeping single-instance behavior completely unchanged.
- **Debounced REST scoreboard refresh on live balls vs pushing full scoreboard every frame:** Keeps `/ws` ball frames tiny, replayable, and decoupled from scoreboard schema evolution. Trade-off: adds one `GET /api/matches` call per connected viewer per delivery.
- **Single-JVM `MatchLockRegistry` + PostgreSQL `FOR UPDATE`:** Eliminates over-lock races cleanly with zero distributed lock infrastructure. Trade-off: locks contend if multiple app instances run without moving coordination purely into SQL.
- **Retain last 5 cycles of balls:** Prevents runaway storage growth on a 500 MB database while keeping recent cycles queryable. Trade-off: old cycle ball-by-ball history is pruned (while `innings_summaries`, `predictions`, and `chat_messages` remain).
- **Separate `/ws` and `/ws/chat` endpoints:** Simple failure isolation and zero risk of chat bursts delaying ball delivery. Trade-off: each viewer holds two WebSocket connections.
- **H2 PostgreSQL-mode for automated tests:** Fast, reliable CI/local test runs without requiring Docker for unit/integration suites. Trade-off: Flyway migrations and Postgres-specific locking (`FOR UPDATE`) are verified separately via Docker Compose and container smoke tests.
- **Static React build bundled inside Spring Boot:** Single origin eliminates CORS complexity and cuts hosting cost in half on free tiers. Trade-off: frontend deploys rebuild the whole container.

---

## 7. What Breaks First at 100,000 Concurrent Fans

Listed in the order they would fail on the current deployment:

1. **Single 512 MB container memory, file descriptors, and Tomcat limits (`SERVER_TOMCAT_MAX_THREADS=25`).**
   100,000 concurrent viewers means ~200,000 open WebSocket connections (`/ws` + `/ws/chat`). Even with zero queued messages, OS sockets and JVM metadata exceed 512 MB RAM and default `ulimit` long before 100k. Worst-case per-session queue limits (`WS_MAX_QUEUE_BYTES=2 MB`) would theoretically allow gigabytes of heap growth during a slow network event.
   *Fix:* Horizontally scale stateless WebSocket gateway nodes (or offload fan-out to a managed edge pub/sub / CDN WS layer) and tune per-session queue limits tightly for mobile traffic.

2. **Database connection pool (`DB_POOL_MAX=5`) and scoreboard refresh thundering herd.**
   Because `MatchCenter.tsx` calls `GET /api/matches` (debounced 150 ms) after every incoming ball, 100k fans would trigger **~40,000 HTTP DB-backed requests/second** (1 ball every 2.5s), plus a massive reconnect burst of `GET /api/matches/{id}/balls`, `/chat`, and `/leaderboard` after any blip. A 5-connection pool saturates in milliseconds.
   *Fix:* Push pre-computed scoreboard snapshots directly over `/ws` (or cache the JSON response in memory/Redis/CDN for 1–2s), serve reconnect replays from Redis/edge cache, and place PgBouncer + read replicas in front of PostgreSQL.

3. **Single-lock fan-out inside `BallWebSocketHub`.**
   `publishBall()` holds `synchronized (state.lock)` while iterating every subscriber in `state.subscribers`. At 100k subscribers per match, serial queue checks + scheduling virtual-thread drains take hundreds of milliseconds and block concurrent joins/leaves.
   *Fix:* Shard subscriber sets across multiple partitions/gateway pods fed by a single Redis Streams / Kafka topic (one writer, many fan-out workers).

4. **In-memory single-node state breaks horizontal scaling.**
   `BallWebSocketHub`, `ChatWebSocketHub`, `ChatRateLimiter`, `AiAskRateLimiter`, `AiCallBudget`, and `MatchLockRegistry` all live in JVM memory. Running 2+ instances splits connected viewers, multiplies per-user rate limits, and risks duplicate simulator ticks unless one dedicated leader/worker owns simulation and state lives in Redis.
   *Fix:* Split the ball simulator into a single-leader worker process; move WS fan-out and sliding-window rate limits to Redis; rely purely on PostgreSQL row locks for prediction/simulation atomicity.

5. **Gemini API rate limits and latency on chat moderation / `/ask`.**
   At 100k fans, even 0.5% active chatters exceeds free-tier RPM/RPD in seconds, pushing nearly all moderation onto `LocalChatBlocklist` and exhausting `/ask` budget.
   *Fix:* Put fast local rules first, batch or tier AI moderation with paid quota / dedicated moderation classifier, and cache popular `/ask` intents per `(matchId, lastSeq, intent)`.

6. **Unbounded fan chat broadcast & storage growth.**
   Broadcasting every chat message to 100k sockets creates quadratic fan-out bandwidth (`N` messages × 100k clients). `chat_messages` and `predictions` also lack retention pruning today.
   *Fix:* Room/shard chat channels or slow-mode/sampling at peak volume, plus retention policies and table partitioning by date or match.
