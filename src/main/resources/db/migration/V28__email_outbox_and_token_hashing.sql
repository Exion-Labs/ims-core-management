-- Dedicated queue for transactional email. Kept separate from outbox_events because webhook and SSE
-- handlers receive every event there. Rows never contain tokens or links.
CREATE TABLE email_outbox (
    id               UUID         PRIMARY KEY,
    tenant_id        UUID         NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    user_id          UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    template         VARCHAR(40)  NOT NULL,
    status           VARCHAR(20)  NOT NULL DEFAULT 'PENDING', -- PENDING, SENT, SKIPPED, SUPERSEDED, FAILED
    attempts         INT          NOT NULL DEFAULT 0,
    next_attempt_at  TIMESTAMPTZ  NOT NULL,
    last_error       VARCHAR(500),
    created_at       TIMESTAMPTZ  NOT NULL,
    sent_at          TIMESTAMPTZ
);

CREATE INDEX ix_email_outbox_due ON email_outbox (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ix_email_outbox_user_template ON email_outbox (user_id, template);

-- Invitation and reset tokens are now stored as SHA-256 hex (same format as refresh_tokens.token_hash).
ALTER TABLE users ADD COLUMN invite_expires_at TIMESTAMPTZ;

UPDATE users
SET invite_token = encode(sha256(convert_to(invite_token, 'UTF8')), 'hex'),
    invite_expires_at = NOW() + INTERVAL '7 days'
WHERE invite_token IS NOT NULL;

-- Existing reset tokens were never delivered to anyone, so they are discarded.
UPDATE users SET reset_token = NULL, reset_expires_at = NULL WHERE reset_token IS NOT NULL;

ALTER TABLE users RENAME COLUMN invite_token TO invite_token_hash;
ALTER TABLE users RENAME COLUMN reset_token TO reset_token_hash;

CREATE INDEX ix_users_invite_token_hash ON users (invite_token_hash) WHERE invite_token_hash IS NOT NULL;
CREATE INDEX ix_users_reset_token_hash ON users (reset_token_hash) WHERE reset_token_hash IS NOT NULL;
