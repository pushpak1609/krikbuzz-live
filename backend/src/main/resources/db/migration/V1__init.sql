-- Krikbuzz Live initial schema (V1)

CREATE TABLE users (
    id            BIGSERIAL PRIMARY KEY,
    email         TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    name          TEXT NOT NULL,
    role          TEXT NOT NULL DEFAULT 'FAN' CHECK (role IN ('FAN', 'ADMIN')),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE matches (
    id            TEXT PRIMARY KEY,
    current_cycle INTEGER NOT NULL DEFAULT 1,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE balls (
    id           BIGSERIAL PRIMARY KEY,
    match_id     TEXT NOT NULL REFERENCES matches (id) ON DELETE CASCADE,
    seq          INTEGER NOT NULL,
    cycle        INTEGER NOT NULL,
    innings      INTEGER NOT NULL CHECK (innings IN (1, 2)),
    over_no      INTEGER NOT NULL CHECK (over_no >= 0),
    ball_in_over INTEGER NOT NULL CHECK (ball_in_over >= 1),
    runs_scored  INTEGER NOT NULL DEFAULT 0 CHECK (runs_scored >= 0),
    extras       INTEGER NOT NULL DEFAULT 0 CHECK (extras >= 0),
    extra_type   TEXT,
    is_wicket    BOOLEAN NOT NULL DEFAULT FALSE,
    wicket_type  TEXT,
    batsman      TEXT,
    bowler       TEXT,
    commentary   TEXT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_balls_match_seq UNIQUE (match_id, seq)
);

CREATE INDEX idx_balls_match_cycle_innings_over
    ON balls (match_id, cycle, innings, over_no);

CREATE TABLE predictions (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    match_id   TEXT NOT NULL REFERENCES matches (id) ON DELETE CASCADE,
    cycle      INTEGER NOT NULL,
    innings    INTEGER NOT NULL CHECK (innings IN (1, 2)),
    over_no    INTEGER NOT NULL CHECK (over_no >= 0),
    bucket     TEXT NOT NULL,
    points     INTEGER,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_predictions_user_match_cycle_innings_over
        UNIQUE (user_id, match_id, cycle, innings, over_no)
);

CREATE INDEX idx_predictions_match_cycle_innings_over
    ON predictions (match_id, cycle, innings, over_no);

CREATE TABLE chat_messages (
    id          BIGSERIAL PRIMARY KEY,
    match_id    TEXT NOT NULL REFERENCES matches (id) ON DELETE CASCADE,
    user_id     BIGINT REFERENCES users (id) ON DELETE SET NULL,
    sender_name TEXT NOT NULL,
    body        TEXT NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_chat_messages_match_created
    ON chat_messages (match_id, created_at);

-- Seed the demo match
INSERT INTO matches (id, current_cycle)
VALUES ('demo', 1)
ON CONFLICT (id) DO NOTHING;
