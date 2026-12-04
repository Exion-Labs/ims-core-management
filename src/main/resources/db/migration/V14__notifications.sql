-- Notification Panel: per-user tenant notifications with cursor pagination & race-free deduplication

CREATE TABLE notifications (
    id                UUID PRIMARY KEY,
    tenant_id         UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    recipient_user_id UUID NOT NULL REFERENCES user_accounts(id) ON DELETE CASCADE,
    type              VARCHAR(64) NOT NULL,
    severity          VARCHAR(16) NOT NULL,
    title             VARCHAR(200) NOT NULL,
    message           TEXT NOT NULL,
    entity_type       VARCHAR(64),
    entity_id         UUID,
    action_url        VARCHAR(512),
    dedupe_key        VARCHAR(255),
    read_at           TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Keyset/cursor pagination for All notifications feed
CREATE INDEX idx_notifications_user_feed
    ON notifications (tenant_id, recipient_user_id, created_at DESC, id DESC);

-- Keyset/cursor pagination + fast unread badge count
CREATE INDEX idx_notifications_user_unread
    ON notifications (tenant_id, recipient_user_id, created_at DESC, id DESC)
    WHERE read_at IS NULL;

-- Race-free deduplication for active (unread) alerts per user
CREATE UNIQUE INDEX uq_notifications_active_dedupe
    ON notifications (tenant_id, recipient_user_id, dedupe_key)
    WHERE read_at IS NULL AND dedupe_key IS NOT NULL;
