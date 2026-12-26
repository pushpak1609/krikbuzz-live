# Krikbuzz Live

Real-time cricket match centre with live WebSocket ball streaming, over-by-over predictions, a live leaderboard, AI-moderated fan chat, and strictly DB-grounded AI commentary, Q&A, and innings recaps.

- **Live Demo:** https://krikbuzz-live-vytx.onrender.com
- **Architecture:** [ARCHITECTURE.md](ARCHITECTURE.md)
- **Progress & API Details:** [PROGRESS.md](PROGRESS.md)

> [!NOTE]
> **Cold-Start Note:** The live demo runs on Render's free tier (512 MB Docker container), which spins down after inactivity. The first request after idle can take **~30–60 seconds** to wake up; once loaded, the frontend WebSocket reconnects automatically with exponential backoff.

## Test Fan Login

Use this fan account on the live demo (or create your own account via Sign up):

- **Email:** `demo@krikbuzz.live`
- **Password:** `DemoFan@123`
- **Role:** `FAN` (predictions, fan chat, Ask Match AI)

*(Admin credentials are configured solely via environment variables and are never committed or listed here.)*

## Feature Status

| Feature | Status | Notes |
| --- | --- | --- |
| Match centre, scoreboard & mobile UI (down to 360px) | Done (live) | Over-grouped ball-by-ball feed, back-to-top button, keyboard focus, ARIA labels/tabs, `aria-live` score & error updates |
| JWT auth & roles (`FAN` / `ADMIN`) | Done (live) | BCrypt passwords, HS256 JWT, `POST /api/matches/{id}/simulate` is ADMIN-only (`401` unauth / `403` FAN) |
| Looping T20 ball simulator & cricket rules | Done (live) | 1 ball / 2.5s, wides/no-balls/byes/leg-byes, run-outs, restart recovery |
| Live WebSocket streaming (`/ws`) | Done (live) | Post-commit broadcast, gap/duplicate-free replay handoff, slow-client eviction; verified with 50-client live test + reconnects (`0` missed, `0` duplicates) |
| Over predictions & live leaderboard | Done (live) | Atomic over lock (`FOR UPDATE`), async scoring (10 exact / 3 neighbouring / 0 opposite), `409` on duplicate/locked, tie-aware ranking |
| Fan chat (`/ws/chat`) | Done (live) | Separate socket, rate-limited (5/10s, `429` + `Retry-After`), Gemini moderation (English/Hindi/Hinglish) + local blocklist fallback (`422`, not stored) |
| Grounded AI commentary (batched) | Done (live) | Viewer-gated 12s batches (max 12 balls), per-ball `NumberGrounder` isolation, template fallback when AI is unavailable/ungrounded |
| Ask Match AI (`POST /api/matches/{id}/ask`) | Done (live) | Rate-limited (5/60s, `429` + `Retry-After`), allowlisted DB queries, `NumberGrounder` guard, offline router fallback |
| Innings summaries (3 highlights) | Done (live) | Async generation + startup/read backfill, idempotent per `(cycle, innings)`, template fallback (live check observed `TEMPLATE` source) |
| Retention pruning & single-container deploy | Done (live) | Deployed on Render + Supabase; retains latest `5` ball cycles to keep a 500 MB DB from filling |
| Contract tests (`ApiContractTest`) | Done (test suite) | Verifies status codes, JSON envelopes, field types, and `/ws` + `/ws/chat` message schemas |
| PWA & offline last scoreboard | Done (live) | Manifest, PNG/SVG icons, build-versioned service worker (`no-cache` headers), `"Offline, last updated"` label; never caches login, chat, or predictions |
| Voice "Ask the match" | Done (live) | Mic button using the browser Web Speech API that fills the question box; hidden if unsupported and handles denied permission |
| Wicket Web Push alerts | Done (live) | VAPID enabled on live server; opt-in/unsubscribe UI (handles denied/unsupported), `V5__push_subscriptions.sql`, pure-JDK RFC 8291/8292 (zero extra deps), real push endpoint allowlist, async sends, dead-subscription cleanup, max 1 alert/min/device |
| Multi-instance WebSocket hub (Redis pub/sub) | Done (local demo only) | Opt-in via `REDIS_URL` (not enabled on live single-instance Render deploy); single simulator instance; relays balls, commentary, summaries & chat with gap/reconnect DB catch-up and zero duplicates; `docker compose --profile scale` |

## Stack

- **Database:** PostgreSQL 17 (Docker Compose locally; Supabase session pooler in production)
- **Backend:** Spring Boot 4.2.1, Java 25, Maven Wrapper, Flyway (`V1`–`V5`), Spring Data JPA, Spring WebSocket, optional Lettuce Redis pub/sub (`REDIS_URL`)
- **Frontend:** Vite, React 19, TypeScript, Tailwind CSS 4
- **Optional AI:** Gemini API (`gemini-3.5-flash-lite`) with strict numeric grounding and offline fallbacks

## Prerequisites

- Docker Desktop
- Java 25
- Node 24

## Local Setup

### 1. Start PostgreSQL

```powershell
docker compose up -d
```

Default local database settings:
- Database: `krikbuzz`
- User: `krik`
- Password: `krik_local`
- Port: `5433` (mapped to container port `5432` to avoid conflicting with a local Postgres install)

### 2. Configure Environment Variables

Copy `.env.example` to `.env` and set your own strong values for `ADMIN_EMAIL`, `ADMIN_PASSWORD`, and `JWT_SECRET` (minimum 32 characters). `.env` is ignored by Git and loaded automatically by Spring Boot.

```powershell
Copy-Item .env.example .env
```

Optional AI settings live in `.env.example` as well (`GEMINI_API_KEY`, `GEMINI_MODEL`, `GEMINI_TIMEOUT_MS`, `AI_COMMENTARY_*`, `AI_ASK_*`, `AI_SUMMARY_ENABLED`). Leave `GEMINI_API_KEY` blank to run completely offline with local fallbacks.

### 3. Start the Backend

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

Runs on `http://localhost:8080`, applies Flyway migrations (`V1__init.sql` → `V5__push_subscriptions.sql`), validates JPA mappings (`ddl-auto: validate`), seeds the `ADMIN` account (from env) and `demo` match if missing, and starts the looping simulator (1 ball / 2.5s).

### 4. Start the Frontend

```powershell
cd frontend
npm install
npm run dev
```

Open the URL printed by Vite (typically `http://localhost:5173`). Vite proxies `/api` and `/ws` (`ws: true`) to `http://localhost:8080`.

### 5. Single-Container Docker Build

```powershell
docker build -t krikbuzz-live:local .
docker run --rm --memory=512m -p 8080:8080 --env-file .env -e DB_URL=jdbc:postgresql://host.docker.internal:5433/krikbuzz krikbuzz-live:local
```

For Render free (512 MB, Docker) with Supabase Postgres, use the Supabase **session pooler** URL (port `5432`, IPv4-compatible) with `?sslmode=require` and set `DB_SSLMODE=require`.

### 6. Optional Local Multi-Instance Demo (Redis Pub/Sub)

The live deployment remains single-instance (no `REDIS_URL`). To test two 512 MB backend instances sharing WebSocket events locally via Redis pub/sub (`app-1` on `:8081` with the simulator enabled, `app-2` on `:8082` with `SIMULATOR_ENABLED=false`):

```powershell
# Start Postgres, Redis, app-1 (:8081), and app-2 (:8082)
docker compose --profile scale up -d --build

# Run the 50-client WebSocket load test split 25/25 across both instances
node scripts/ws-load-test.mjs --host=localhost:8081,localhost:8082 --clients=50 --duration-ms=20000 --reconnect-sample=10

# Stop the scale demo containers (keeps postgres running if started separately)
docker compose --profile scale stop app-1 app-2 redis
```

Without `REDIS_URL` set, `NoOpWsEventRelay` is active and single-instance behavior is completely unchanged. When `REDIS_URL` is set, `RedisWsEventRelay` relays balls, AI commentary upgrades, innings summaries, viewer presence, and fan chat across separate Redis channels (`match-events` and `chat-events`), handles Redis outages gracefully (fail-fast publish, local fan-out continues), and catches up missed balls, chat, and summaries from PostgreSQL on gaps or reconnect with zero duplicates.

## Running Tests & Builds

```powershell
# Backend unit, integration, WebSocket, and contract tests (uses H2 PostgreSQL mode)
cd backend
.\mvnw.cmd test

# Frontend type-check, production build, and service worker cache versioning
cd ..\frontend
npm run build

# Optional: 50-client WebSocket load test against a running backend (or comma-separated instances)
node scripts/ws-load-test.mjs
node scripts/ws-load-test.mjs --host=localhost:8081,localhost:8082 --clients=50 --reconnect-sample=10
```

## API & WebSocket Summary

### Public
- `GET /api/health` → `{"status":"ok"}`
- `GET /api/matches` → matches with server-computed scoreboards
- `GET /api/matches/{id}/balls?since=<seq>` → `{"balls":[...]}` ordered by `seq`
- `GET /api/matches/{id}/leaderboard` → prediction leaderboard (optional `?cycle=<n>`)
- `GET /api/matches/{id}/chat?limit=<n>` → recent fan chat history, oldest-first (default `50`, max `100`)
- `GET /api/matches/{id}/summaries` → grounded innings recaps with 3 highlights (optional `?cycle=<n>`)
- `GET /api/push/public-key` → `{enabled, publicKey}` for Web Push wicket alerts
- `POST /api/matches/{id}/push-subscriptions` → registers/updates a browser push subscription (strictly allows real push service endpoints)
- `DELETE /api/matches/{id}/push-subscriptions` → unsubscribes a browser push endpoint
- `POST /api/auth/signup` → creates a `FAN` account (`{token, user}`)
- `POST /api/auth/login` → verifies credentials (`{token, user}`)
- `WS /ws?matchId=<id>&since=<seq>` → live & replayed `type: "ball"` deliveries plus `type: "commentary"` and `type: "innings_summary"` frames
- `WS /ws/chat?matchId=<id>` → live `type: "chat"` frames (isolated from `/ws`)

### Authenticated (`Authorization: Bearer <JWT>`)
- `POST /api/matches/{id}/predictions` → `{innings, over, bucket}` (`over` is 0-based; buckets `"0-5"`, `"6-10"`, `"11+"`)
- `GET /api/matches/{id}/predictions` → current user's picks (optional `?allCycles=true`)
- `POST /api/matches/{id}/chat` → `{text}` (rate-limited `5 / 10s`; AI-moderated English/Hindi/Hinglish)
- `POST /api/matches/{id}/ask` → `{question}` → `{"answer":"..."}` (rate-limited `5 / 60s`; DB-computed + `NumberGrounder`)

### Admin-Only (`ADMIN` JWT)
- `POST /api/matches/{id}/simulate` → triggers and persists one simulated delivery

## Prediction Scoring Rules

- Ordered buckets: `"0-5"`, `"6-10"`, `"11+"` (includes batter runs and all extras in the over).
- Only unstarted overs in the current cycle are open (`over` is 0-based, matching `ball.over`). The first ball of an over — including a wide or no-ball — locks it atomically.
- One prediction per fan per over per cycle (`409 prediction_exists` on duplicate).
- Scored once asynchronously when an over completes (or innings ends mid-over):
  - **10 pts** exact bucket
  - **3 pts** neighbouring bucket (`0-5` ↔ `6-10` ↔ `11+`)
  - **0 pts** opposite end (`0-5` vs `11+`)

## Environment Variables

Key variables (full template in [.env.example](.env.example)):

| Variable | Default | Purpose |
| --- | --- | --- |
| `PORT` | `8080` | HTTP port (set automatically by Render) |
| `DB_URL` | `jdbc:postgresql://localhost:5433/krikbuzz` | JDBC connection URL |
| `DB_USER` | `krik` | Postgres username |
| `DB_PASSWORD` | *(required)* | Postgres password (no hardcoded default) |
| `DB_SSLMODE` | `prefer` | Use `require` for Supabase |
| `DB_POOL_MAX` / `DB_POOL_MIN_IDLE` | `5` / `1` | Hikari pool bounds |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME` | *(env required)* | Initial `ADMIN` account seeded on startup |
| `JWT_SECRET`, `JWT_EXPIRATION_SECONDS` | *(env required)* / `86400` | HS256 signing key (≥ 32 chars) and TTL |
| `WS_ALLOWED_ORIGIN_PATTERNS` | `*` | Restrict to `https://<app>.onrender.com` in prod |
| `SIMULATOR_ENABLED`, `SIMULATOR_MATCH_ID`, `SIMULATOR_INTERVAL_MS`, `SIMULATOR_RETAIN_CYCLES` | `true`, `demo`, `2500`, `5` | Ball simulator loop and retention pruning |
| `GEMINI_API_KEY`, `GEMINI_MODEL`, `GEMINI_TIMEOUT_MS`, `CHAT_GEMINI_TIMEOUT_MS` | *(optional)*, `gemini-3.5-flash-lite`, `2500`, `1200` | Gemini API config (chat moderation capped at `1200ms` with local fallback) |
| `CHAT_RATE_LIMIT_MAX_MESSAGES`, `CHAT_RATE_LIMIT_WINDOW_SECONDS` | `5`, `10` | Per-user chat rate limit |
| `AI_COMMENTARY_ENABLED`, `AI_COMMENTARY_BATCH_INTERVAL_MS`, `AI_COMMENTARY_MAX_BATCH_SIZE`, `AI_COMMENTARY_MAX_RPM`, `AI_COMMENTARY_MIN_INTERVAL_MS`, `AI_COMMENTARY_MAX_RPD` | `true`, `12000`, `12`, `5`, `10000`, `350` | Batched commentary & free-tier budget controls |
| `AI_ASK_RATE_LIMIT_MAX`, `AI_ASK_RATE_LIMIT_WINDOW_SECONDS`, `AI_ASK_MAX_QUESTION_LENGTH` | `5`, `60`, `250` | Per-user `/ask` rate limit and question cap |
| `AI_SUMMARY_ENABLED` | `true` | Enable innings summary generation & backfill |
| `VAPID_PUBLIC_KEY`, `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT` | *(optional)*, *(optional)*, `mailto:noreply@krikbuzz.live` | P-256 VAPID keys (base64url raw 65B pub / 32B priv) for Web Push wicket alerts |
| `PUSH_ENABLED`, `PUSH_MIN_INTERVAL_SECONDS`, `PUSH_MAX_SUBSCRIPTIONS`, `PUSH_MAX_CONCURRENT_SENDS`, `PUSH_HTTP_TIMEOUT_MS` | `true`, `60`, `5000`, `8`, `5000` | Web Push cooldown (1/min/device), row cap, and 512 MB concurrency bounds |
| `REDIS_URL`, `REDIS_CHANNEL_PREFIX`, `INSTANCE_ID` | *(blank = off)*, `krikbuzz`, *(random UUID)* | Optional Redis pub/sub relay for local multi-instance demo (leave blank for single-instance mode) |
| `REDIS_RECONNECT_INTERVAL_MS`, `REDIS_PRESENCE_TTL_SECONDS`, `REDIS_PRESENCE_HEARTBEAT_MS` | `2000`, `15`, `5000` | Redis reconnect retry interval and cross-instance viewer presence heartbeat/TTL |

## Honest AI Usage Log

- **Planning & design:** **Claude** was used for architecture planning, breaking requirements into milestones, reviewing edge cases (WebSocket replay races, atomic over locking, numeric grounding), and drafting technical specifications.
- **Coding & verification:** **Antigravity with Gemini** was used to write and refactor the Spring Boot backend, Flyway migrations, React/TypeScript frontend, unit/integration/contract tests, Dockerfile, accessibility improvements, and documentation.
- **Verification discipline:** All generated code was verified by running automated Maven test suites, Vite/TypeScript production builds, Docker 512 MB runtime checks, and WebSocket load tests (`scripts/ws-load-test.mjs`). AI features inside the running app use Gemini (`gemini-3.5-flash-lite`) strictly as a bounded, grounded wording/classification/moderation layer with deterministic offline fallbacks.
