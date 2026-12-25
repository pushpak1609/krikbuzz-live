-- Krikbuzz Live prediction scoring and validation additions (V3)

ALTER TABLE predictions
    ADD COLUMN actual_runs   INTEGER,
    ADD COLUMN actual_bucket TEXT,
    ADD COLUMN scored_at     TIMESTAMPTZ,
    ADD CONSTRAINT chk_predictions_bucket
        CHECK (bucket IN ('0-5', '6-10', '11+')),
    ADD CONSTRAINT chk_predictions_actual_bucket
        CHECK (actual_bucket IS NULL OR actual_bucket IN ('0-5', '6-10', '11+'));

CREATE INDEX IF NOT EXISTS idx_predictions_match_user_points
    ON predictions (match_id, user_id)
    WHERE points IS NOT NULL;
