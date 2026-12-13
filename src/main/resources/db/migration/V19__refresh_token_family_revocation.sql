ALTER TABLE refresh_tokens
    ADD COLUMN family_id UUID,
    ADD COLUMN explicitly_revoked BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE refresh_tokens
SET family_id = id
WHERE family_id IS NULL;

CREATE INDEX idx_refresh_tokens_family_id ON refresh_tokens(family_id);
