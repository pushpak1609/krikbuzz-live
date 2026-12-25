-- Krikbuzz Live AI innings summaries (V4)

CREATE TABLE innings_summaries (
    id              BIGSERIAL PRIMARY KEY,
    match_id        TEXT NOT NULL REFERENCES matches (id) ON DELETE CASCADE,
    cycle           INTEGER NOT NULL,
    innings         INTEGER NOT NULL CHECK (innings IN (1, 2)),
    batting_team    TEXT NOT NULL,
    bowling_team    TEXT NOT NULL,
    runs            INTEGER NOT NULL,
    wickets         INTEGER NOT NULL,
    overs           TEXT NOT NULL,
    summary_text    TEXT NOT NULL,
    highlight_one   TEXT NOT NULL,
    highlight_two   TEXT NOT NULL,
    highlight_three TEXT NOT NULL,
    source          TEXT NOT NULL CHECK (source IN ('GEMINI', 'TEMPLATE')),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_innings_summaries_match_cycle_innings UNIQUE (match_id, cycle, innings)
);

CREATE INDEX idx_innings_summaries_match_cycle
    ON innings_summaries (match_id, cycle DESC, innings DESC);
