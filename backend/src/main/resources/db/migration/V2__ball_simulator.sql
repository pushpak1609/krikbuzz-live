-- Krikbuzz Live ball simulator and scoreboard schema additions (V2)

ALTER TABLE matches
    ADD COLUMN team_one    TEXT    NOT NULL DEFAULT 'Mumbai Strikers',
    ADD COLUMN team_two    TEXT    NOT NULL DEFAULT 'Bangalore Royals',
    ADD COLUMN total_overs INTEGER NOT NULL DEFAULT 20 CHECK (total_overs >= 1),
    ADD COLUMN last_seq    INTEGER NOT NULL DEFAULT 0 CHECK (last_seq >= 0);

UPDATE matches m
SET last_seq = COALESCE((SELECT MAX(b.seq) FROM balls b WHERE b.match_id = m.id), 0);

ALTER TABLE balls
    ADD COLUMN non_striker      TEXT,
    ADD COLUMN dismissed_player TEXT,
    ADD COLUMN is_legal_ball    BOOLEAN NOT NULL DEFAULT TRUE;

UPDATE balls
SET is_legal_ball = FALSE
WHERE extra_type IN ('WIDE', 'NO_BALL');

CREATE INDEX IF NOT EXISTS idx_balls_match_cycle_seq
    ON balls (match_id, cycle, seq);
