# Krikbuzz Live

Real-time cricket match centre (project skeleton and database setup).

**Live Demo:** https://krikbuzz-live-vytx.onrender.com

## Stack

- **Database:** PostgreSQL 17 (Docker Compose)
- **Backend:** Spring Boot 4.2.1, Java 25, Maven Wrapper, Flyway, Spring Data JPA
- **Frontend:** Vite, React, TypeScript, Tailwind CSS

## Prerequisites

- Docker Desktop
- Java 25
- Node 24

## Getting Started

### 1. Start PostgreSQL

```powershell
docker compose up -d
```

Default local credentials:
- Database: `krikbuzz`
- User: `krik`
- Password: `krik_local`
- Port: `5433` (mapped to container port `5432` to avoid conflicting with local PostgreSQL installations on `5432`)

### 2. Configure Environment Variables

Copy `.env.example` to `.env` and fill in strong values for `ADMIN_EMAIL`, `ADMIN_PASSWORD`, and `JWT_SECRET` (at least 32 characters). `.env` is ignored by Git and loaded automatically on startup.

```powershell
Copy-Item .env.example .env
```

### 3. Start the Backend

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

The backend runs on `http://localhost:8080`, runs Flyway migrations (`V1__init.sql`, `V2__ball_simulator.sql`, `V3__predictions.sql`, `V4__innings_summaries.sql`) automatically, validates Hibernate mappings (`ddl-auto: validate`), seeds the initial `ADMIN` account and `demo` match if missing, starts the looping ball simulator for `demo` (one delivery every 2.5 seconds), and exposes:

- `GET /api/health` → `{"status":"ok"}` (public)
- `GET /api/matches` → matches with server-computed scoreboards (public)
- `GET /api/matches/{id}/balls?since=<seq>` → `{"balls":[...]}` ordered by `seq` (public)
- `GET /api/matches/{id}/leaderboard` → live prediction leaderboard (public; optional `?cycle=<n>`)
- `GET /api/matches/{id}/chat?limit=<n>` → recent fan chat history, oldest-first (public; default `50`, max `100`)
- `GET /api/matches/{id}/summaries` → grounded innings summaries with 3 highlights (public; optional `?cycle=<n>`)
- `POST /api/auth/signup` → creates a `FAN` account and returns `{token, user}` (public)
- `POST /api/auth/login` → verifies credentials and returns `{token, user}` (public)
- `POST /api/matches/{id}/predictions` → submits an over prediction `{innings, over, bucket}` (login required; `over` is 0-based)
- `GET /api/matches/{id}/predictions` → lists the logged-in user's predictions for the current cycle (login required; optional `?allCycles=true`)
- `POST /api/matches/{id}/chat` → posts a fan chat message `{text}` (login required; rate-limited to `5` per `10s` per user; AI-moderated for English/Hindi/Hinglish)
- `POST /api/matches/{id}/ask` → asks a match question `{question}` returning `{"answer":"..."}` (login required; rate-limited to `5` per `60s` per user; DB-computed stats with strict numeric grounding & offline fallback)
- `POST /api/matches/{id}/simulate` → simulates one delivery (`ADMIN` Bearer JWT required)
- `WS /ws?matchId=<id>&since=<seq>` → live & replayed ball deliveries plus async `type: "commentary"` and `type: "innings_summary"` updates (public)
- `WS /ws/chat?matchId=<id>` → live fan chat messages (public, separate from `/ws`)

### Prediction Rules & Scoring

- Allowed run buckets (ordered): `"0-5"`, `"6-10"`, `"11+"`. Runs include batter runs and all extras in that over.
- Only unstarted overs in the current cycle are open (`over` is 0-based, matching `ball.over`). The first delivery of an over — even a wide or no-ball — locks it atomically with the ball simulator.
- One prediction per fan per over per cycle (enforced by a database unique constraint; duplicates return `409`).
- Each over is scored **once** asynchronously after it finishes (or immediately if an innings ends mid-over, using runs scored in the balls bowled in that over):
  - **10 points** for the exact bucket.
  - **3 points** for the **next** bucket, defined here as a **neighbouring** bucket (`0-5` ↔ `6-10` ↔ `11+`, distance 1):
    - If actual is `0-5`, `6-10` scores 3.
    - If actual is `6-10`, both `0-5` and `11+` score 3.
    - If actual is `11+`, `6-10` scores 3.
  - **0 points** for opposite-end buckets (`0-5` vs `11+`).

Database, security, server, and simulator settings can be overridden via environment variables (or `.env`):
- `PORT` (default: `8080`; set automatically by Render)
- `DB_URL` (default: `jdbc:postgresql://localhost:5433/krikbuzz`)
- `DB_USER` (default: `krik`)
- `DB_PASSWORD` (required; no hardcoded default)
- `DB_SSLMODE` (default: `prefer`; use `require` for Supabase)
- `DB_POOL_MAX` (default: `5`), `DB_POOL_MIN_IDLE` (default: `1`)
- `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME`
- `JWT_SECRET`, `JWT_EXPIRATION_SECONDS`
- `WS_ALLOWED_ORIGIN_PATTERNS` (default: `*`; set to `https://<your-app>.onrender.com` in production)
- `SIMULATOR_ENABLED` (default: `true`)
- `SIMULATOR_MATCH_ID` (default: `demo`)
- `SIMULATOR_INTERVAL_MS` (default: `2500`)
- `SIMULATOR_RETAIN_CYCLES` (default: `5`)
- `GEMINI_API_KEY` (optional; enables Gemini AI moderation for English, Hindi, and Hinglish fan chat; falls back to the local blocklist when unset, timed out, or quota-limited)
- `GEMINI_MODEL` (default: `gemini-3.5-flash-lite`)
- `GEMINI_TIMEOUT_MS` (default: `2500`)
- `CHAT_RATE_LIMIT_MAX_MESSAGES` (default: `5`), `CHAT_RATE_LIMIT_WINDOW_SECONDS` (default: `10`)
- `AI_COMMENTARY_ENABLED` (default: `true`), `AI_COMMENTARY_MAX_RPM` (default: `5`), `AI_COMMENTARY_MIN_INTERVAL_MS` (default: `10000`), `AI_COMMENTARY_BATCH_INTERVAL_MS` (default: `12000`), `AI_COMMENTARY_MAX_BATCH_SIZE` (default: `12`), `AI_COMMENTARY_MAX_RPD` (default: `350`)
- `AI_ASK_RATE_LIMIT_MAX` (default: `5`), `AI_ASK_RATE_LIMIT_WINDOW_SECONDS` (default: `60`), `AI_ASK_MAX_QUESTION_LENGTH` (default: `250`)
- `AI_SUMMARY_ENABLED` (default: `true`)

### 4. Start the Frontend

```powershell
cd frontend
npm install
npm run dev
```

Open the URL printed by Vite (typically `http://localhost:5173`). It calls `/api/health`, which Vite proxies to `http://localhost:8080`.

### 5. Docker Build (Single URL for UI, `/api`, and `/ws`)

```powershell
docker build -t krikbuzz-live:local .
docker run --rm --memory=512m -p 8080:8080 --env-file .env -e DB_URL=jdbc:postgresql://host.docker.internal:5433/krikbuzz krikbuzz-live:local
```

For Render free (512 MB, Docker) with Supabase Postgres, use the Supabase **session pooler** connection string (port `5432`, IPv4-compatible) with `?sslmode=require` and set `DB_SSLMODE=require`.
