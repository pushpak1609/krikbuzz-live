-- Krikbuzz Live Web Push subscriptions (V5)

CREATE TABLE push_subscriptions (
    id                 BIGSERIAL PRIMARY KEY,
    match_id           TEXT NOT NULL REFERENCES matches (id) ON DELETE CASCADE,
    endpoint           TEXT NOT NULL UNIQUE,
    p256dh             TEXT NOT NULL,
    auth               TEXT NOT NULL,
    last_notified_at   TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_push_subscriptions_match_id
    ON push_subscriptions (match_id);
