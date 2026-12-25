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

The backend runs on `http://localhost:8080`, runs Flyway migrations (`V1__init.sql`, `V2__ball_simulator.sql`) automatically, validates Hibernate mappings (`ddl-auto: validate`), seeds the initial `ADMIN` account and `demo` match if missing, starts the looping ball simulator for `demo` (one delivery every 2.5 seconds), and exposes:

- `GET /api/health` → `{"status":"ok"}` (public)
- `GET /api/matches` → matches with server-computed scoreboards (public)
- `GET /api/matches/{id}/balls?since=<seq>` → `{"balls":[...]}` ordered by `seq` (public)
- `POST /api/auth/signup` → creates a `FAN` account and returns `{token, user}` (public)
- `POST /api/auth/login` → verifies credentials and returns `{token, user}` (public)
- `POST /api/matches/{id}/simulate` → simulates one delivery (`ADMIN` Bearer JWT required)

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
