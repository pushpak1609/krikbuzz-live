# Krikbuzz Live

Real-time cricket match centre (project skeleton and database setup).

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

The backend runs on `http://localhost:8080`, runs Flyway migration `V1__init.sql` automatically, validates Hibernate mappings (`ddl-auto: validate`), seeds the initial `ADMIN` account if missing, and exposes:

- `GET /api/health` → `{"status":"ok"}` (public)
- `POST /api/auth/signup` → creates a `FAN` account and returns `{token, user}` (public)
- `POST /api/auth/login` → verifies credentials and returns `{token, user}` (public)
- `POST /api/matches/{id}/simulate` → placeholder endpoint (`ADMIN` Bearer JWT required)

Database and security settings can be overridden via environment variables (or `.env`):
- `DB_URL` (default: `jdbc:postgresql://localhost:5433/krikbuzz`)
- `DB_USER` (default: `krik`)
- `DB_PASSWORD` (default: `krik_local`)
- `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `ADMIN_NAME`
- `JWT_SECRET`, `JWT_EXPIRATION_SECONDS`

### 4. Start the Frontend

```powershell
cd frontend
npm install
npm run dev
```

Open the URL printed by Vite (typically `http://localhost:5173`). It calls `/api/health`, which Vite proxies to `http://localhost:8080`.
