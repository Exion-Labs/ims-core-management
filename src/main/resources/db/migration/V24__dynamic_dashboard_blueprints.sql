-- Story 9: Dynamic Dashboard Blueprint Engine & Multi-Vertical Presets

-- 1. Add business_vertical column to tenants (default TRADE_SPAREPARTS for full backward compatibility)
ALTER TABLE tenants
    ADD COLUMN IF NOT EXISTS business_vertical VARCHAR(32) NOT NULL DEFAULT 'TRADE_SPAREPARTS';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_tenants_business_vertical'
    ) THEN
        ALTER TABLE tenants
            ADD CONSTRAINT chk_tenants_business_vertical
            CHECK (business_vertical IN ('TRADE_SPAREPARTS', 'SALON', 'FLOWER_DECOR'));
    END IF;
END $$;

-- 2. Backfill FINANCE:VIEW onto existing Administrator system roles
UPDATE roles
SET permissions = permissions || '["FINANCE:VIEW"]'::jsonb
WHERE system_role = TRUE
  AND name = 'Administrator'
  AND NOT (permissions ? 'FINANCE:VIEW');

-- 3. Create tenant-scoped dashboard_blueprints table
CREATE TABLE IF NOT EXISTS dashboard_blueprints (
    id              UUID PRIMARY KEY,
    tenant_id       UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    user_id         UUID NULL,
    preset_code     VARCHAR(32) NOT NULL DEFAULT 'TRADE_SPAREPARTS',
    title           VARCHAR(150) NOT NULL,
    schema_version  INT NOT NULL DEFAULT 1,
    widgets         JSONB NOT NULL DEFAULT '[]'::jsonb,
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    version         BIGINT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by      UUID,
    updated_by      UUID,
    CONSTRAINT chk_dashboard_blueprints_preset_code
        CHECK (preset_code IN ('TRADE_SPAREPARTS', 'SALON', 'FLOWER_DECOR', 'CUSTOM')),
    CONSTRAINT uq_dashboard_blueprints_tenant_id
        UNIQUE (tenant_id, id),
    CONSTRAINT fk_dashboard_blueprints_user
        FOREIGN KEY (tenant_id, user_id) REFERENCES users(tenant_id, id) ON DELETE CASCADE
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_dashboard_blueprint_tenant_default
    ON dashboard_blueprints (tenant_id)
    WHERE user_id IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_dashboard_blueprint_user
    ON dashboard_blueprints (tenant_id, user_id)
    WHERE user_id IS NOT NULL;
