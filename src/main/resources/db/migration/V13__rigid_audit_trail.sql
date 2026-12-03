-- Story 4: Rigid Compliance Audit Trail & Platform Operator Audit

-- 1. Evolve audit_event with monotonic audit_seq tie-breaker, structured taxonomy,
--    human-readable entity_label, before/after JSONB snapshots, and correlation metadata.
ALTER TABLE audit_event
    ADD COLUMN audit_seq       BIGINT GENERATED ALWAYS AS IDENTITY,
    ADD COLUMN event_key       VARCHAR(180),
    ADD COLUMN category        VARCHAR(48),
    ADD COLUMN entity_label    VARCHAR(200),
    ADD COLUMN outcome         VARCHAR(24) NOT NULL DEFAULT 'SUCCESS',
    ADD COLUMN source          VARCHAR(32) NOT NULL DEFAULT 'WEB_UI',
    ADD COLUMN user_agent      VARCHAR(500),
    ADD COLUMN correlation_id  VARCHAR(100),
    ADD COLUMN before_state    JSONB,
    ADD COLUMN after_state     JSONB,
    ADD COLUMN details         JSONB NOT NULL DEFAULT '{}'::jsonb;

-- Temporarily disable immutability trigger ONLY during V13 migration to backfill legacy rows
ALTER TABLE audit_event DISABLE TRIGGER trg_audit_event_immutable;

UPDATE audit_event
SET category = CASE
        WHEN entity_type IN ('Tenant', 'Organization', 'ORGANIZATION', 'UserAccount', 'USER', 'USER_ACCESS', 'Role', 'ROLE', 'ApiToken', 'API_TOKEN', 'TenantSetting', 'TENANT_SETTING', 'ReferenceSequence', 'REFERENCE_SEQUENCE', 'SupportSession', 'SUPPORT_SESSION') THEN 'IDENTITY_ACCESS'
        WHEN entity_type IN ('Part', 'PART', 'PartCategory', 'PART_CATEGORY', 'ParameterTemplate', 'PARAMETER_TEMPLATE', 'PartParameter', 'PART_PARAMETER', 'BomItem', 'BOM_ITEM', 'BomItemSubstitute') THEN 'CATALOG_BOM'
        WHEN entity_type IN ('Company', 'COMPANY', 'Contact', 'COMPANY_CONTACT', 'Address', 'COMPANY_ADDRESS', 'ManufacturerPart', 'MANUFACTURER_PART', 'SupplierPart', 'SUPPLIER_PART', 'SupplierPriceBreak', 'SUPPLIER_PRICE_BREAK', 'ExchangeRate', 'EXCHANGE_RATE') THEN 'PARTNERS_FX'
        WHEN entity_type IN ('StockLocation', 'STOCK_LOCATION', 'PartTestTemplate', 'PART_TEST_TEMPLATE') THEN 'WAREHOUSE_CONFIG'
        WHEN entity_type IN ('PurchaseOrder', 'PURCHASE_ORDER', 'PurchaseReturnOrder', 'PURCHASE_RETURN_ORDER') THEN 'PURCHASING'
        WHEN entity_type IN ('SalesOrder', 'SALES_ORDER', 'ReturnOrder', 'RETURN_ORDER', 'TransferOrder', 'TRANSFER_ORDER', 'CustomerPaymentReceipt', 'CUSTOMER_PAYMENT_RECEIPT') THEN 'FULFILLMENT'
        WHEN entity_type IN ('BuildOrder', 'BUILD_ORDER') THEN 'MANUFACTURING'
        ELSE 'COLLABORATION_IO'
    END,
    outcome = CASE WHEN action = 'LOGIN_FAILED' THEN 'REJECTED' ELSE 'SUCCESS' END,
    action  = CASE WHEN action = 'LOGIN_FAILED' THEN 'LOGIN' ELSE action END,
    changes = CASE WHEN jsonb_typeof(changes) = 'array' THEN changes ELSE '[]'::jsonb END
WHERE category IS NULL;

ALTER TABLE audit_event ENABLE TRIGGER trg_audit_event_immutable;

ALTER TABLE audit_event
    ALTER COLUMN category SET NOT NULL,
    ALTER COLUMN changes SET DEFAULT '[]'::jsonb;

-- Replace ON DELETE CASCADE with ON DELETE RESTRICT on tenant_id so audit history cannot be cascade-deleted
ALTER TABLE audit_event
    DROP CONSTRAINT IF EXISTS audit_event_tenant_id_fkey,
    ADD CONSTRAINT fk_audit_event_tenant FOREIGN KEY (tenant_id) REFERENCES tenants(id) ON DELETE RESTRICT;

CREATE UNIQUE INDEX uq_audit_event_key
    ON audit_event(tenant_id, event_key) WHERE event_key IS NOT NULL;

CREATE INDEX idx_audit_event_cursor
    ON audit_event(tenant_id, occurred_at DESC, audit_seq DESC);

CREATE INDEX idx_audit_event_category_cursor
    ON audit_event(tenant_id, category, occurred_at DESC, audit_seq DESC);

CREATE INDEX idx_audit_event_outcome_cursor
    ON audit_event(tenant_id, outcome, occurred_at DESC, audit_seq DESC);

CREATE INDEX idx_audit_event_correlation
    ON audit_event(tenant_id, correlation_id) WHERE correlation_id IS NOT NULL;

-- 2. Harden platform_audit_log with audit_seq, structured fields, and DB-level immutability trigger
ALTER TABLE platform_audit_log
    ADD COLUMN audit_seq       BIGINT GENERATED ALWAYS AS IDENTITY,
    ADD COLUMN event_key       VARCHAR(180),
    ADD COLUMN actor_type      VARCHAR(32) NOT NULL DEFAULT 'PLATFORM_OPERATOR',
    ADD COLUMN target_label    VARCHAR(200),
    ADD COLUMN outcome         VARCHAR(24) NOT NULL DEFAULT 'SUCCESS',
    ADD COLUMN reason          VARCHAR(500),
    ADD COLUMN request_id      VARCHAR(100),
    ADD COLUMN ip              VARCHAR(64),
    ADD COLUMN user_agent      VARCHAR(500),
    ADD COLUMN before_state    JSONB,
    ADD COLUMN after_state     JSONB,
    ADD COLUMN changes         JSONB NOT NULL DEFAULT '[]'::jsonb;

CREATE UNIQUE INDEX uq_platform_audit_event_key
    ON platform_audit_log(event_key) WHERE event_key IS NOT NULL;

DROP INDEX IF EXISTS idx_platform_audit_occurred;
CREATE INDEX idx_platform_audit_cursor
    ON platform_audit_log(occurred_at DESC, audit_seq DESC);
CREATE INDEX idx_platform_audit_target
    ON platform_audit_log(target_type, target_id, occurred_at DESC, audit_seq DESC);

CREATE OR REPLACE FUNCTION prevent_platform_audit_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'platform_audit_log is immutable and cannot be updated or deleted';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_platform_audit_log_immutable
BEFORE UPDATE OR DELETE ON platform_audit_log
FOR EACH ROW EXECUTE FUNCTION prevent_platform_audit_mutation();
