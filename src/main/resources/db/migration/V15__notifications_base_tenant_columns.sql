-- Align notifications with BaseTenantEntity (audit + metadata columns)
ALTER TABLE notifications
    ADD COLUMN updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN created_by UUID,
    ADD COLUMN updated_by UUID,
    ADD COLUMN metadata   JSONB NOT NULL DEFAULT '{}'::jsonb;
