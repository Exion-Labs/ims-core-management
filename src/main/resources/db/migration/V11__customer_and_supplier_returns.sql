-- V11__customer_and_supplier_returns.sql
-- Story 2: Customer & Supplier Returns (RMA + RTV)
-- 1) Customer RMA financial credit, counter returns, replacement SO link, and settlement ledger
-- 2) Supplier RTV (Return to Vendor) orders, lines (including RMA->RTV lineage), and settlement ledger
-- 3) Seed RTV reference sequence for existing tenants

-- 1. Extend return_orders
ALTER TABLE return_orders
    ADD COLUMN currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    ADD COLUMN resolution_type VARCHAR(24) NOT NULL DEFAULT 'REFUND',
    ADD COLUMN replacement_sales_order_id UUID,
    ADD COLUMN restocking_fee NUMERIC(19, 4) NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_ro_resolution_type CHECK (resolution_type IN ('REFUND', 'EXCHANGE', 'MIXED', 'STORE_CREDIT')),
    ADD CONSTRAINT chk_ro_restocking_fee CHECK (restocking_fee >= 0),
    ADD CONSTRAINT fk_ro_replacement_so FOREIGN KEY (tenant_id, replacement_sales_order_id)
        REFERENCES sales_orders(tenant_id, id) ON DELETE SET NULL;

CREATE INDEX idx_ro_replacement_so ON return_orders(tenant_id, replacement_sales_order_id);

-- 2. Extend return_order_line_items (support both tracked StockItem returns and walk-in counter returns by Part)
ALTER TABLE return_order_line_items
    ADD COLUMN part_id UUID,
    ADD COLUMN sales_order_line_item_id UUID,
    ADD COLUMN serial_number VARCHAR(100),
    ADD COLUMN unit_credit_price NUMERIC(19, 6) NOT NULL DEFAULT 0,
    ADD COLUMN price_overridden BOOLEAN NOT NULL DEFAULT FALSE,
    ADD CONSTRAINT chk_roli_unit_credit_price CHECK (unit_credit_price >= 0);

UPDATE return_order_line_items roli
SET part_id = si.part_id
FROM stock_items si
WHERE roli.tenant_id = si.tenant_id
  AND roli.stock_item_id = si.id
  AND roli.part_id IS NULL;

ALTER TABLE return_order_line_items
    ALTER COLUMN part_id SET NOT NULL,
    ALTER COLUMN stock_item_id DROP NOT NULL,
    ADD CONSTRAINT fk_roli_part FOREIGN KEY (tenant_id, part_id) REFERENCES parts(tenant_id, id),
    ADD CONSTRAINT fk_roli_so_line FOREIGN KEY (tenant_id, sales_order_line_item_id)
        REFERENCES sales_order_line_items(tenant_id, id) ON DELETE SET NULL;

CREATE INDEX idx_roli_stock_item ON return_order_line_items(tenant_id, stock_item_id);

-- 3. Customer RMA settlements (refunds, customer top-up payments, store credit)
CREATE TABLE return_order_settlements (
    id                      UUID PRIMARY KEY,
    tenant_id               UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    return_order_id         UUID NOT NULL,
    settlement_type         VARCHAR(32) NOT NULL,
    amount                  NUMERIC(19, 4) NOT NULL,
    currency                VARCHAR(3) NOT NULL DEFAULT 'USD',
    payment_method          VARCHAR(32) NOT NULL DEFAULT 'CASH',
    reference               VARCHAR(128),
    settled_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    remaining_credit_amount NUMERIC(19, 4),
    notes                   VARCHAR(500),
    metadata                JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by              UUID,
    updated_by              UUID,
    UNIQUE (tenant_id, id),
    CONSTRAINT chk_ros_type CHECK (settlement_type IN ('CUSTOMER_REFUND', 'CUSTOMER_PAYMENT', 'STORE_CREDIT')),
    CONSTRAINT chk_ros_amount CHECK (amount > 0),
    CONSTRAINT chk_ros_method CHECK (payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'STORE_CREDIT', 'OTHER')),
    CONSTRAINT fk_ros_ro FOREIGN KEY (tenant_id, return_order_id)
        REFERENCES return_orders(tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_ros_ro ON return_order_settlements(tenant_id, return_order_id);

-- 4. Supplier Return Orders (RTV)
CREATE TABLE purchase_return_orders (
    id                   UUID PRIMARY KEY,
    tenant_id            UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    reference            VARCHAR(64) NOT NULL,
    supplier_id          UUID NOT NULL,
    purchase_order_id    UUID,
    status               VARCHAR(32) NOT NULL DEFAULT 'PENDING',
    resolution_type      VARCHAR(24) NOT NULL DEFAULT 'REPLACEMENT',
    currency             VARCHAR(3) NOT NULL DEFAULT 'USD',
    shipped_date         DATE,
    target_date          DATE,
    completion_date      DATE,
    tracking_number      VARCHAR(128),
    carrier              VARCHAR(128),
    debit_note_reference VARCHAR(128),
    description          VARCHAR(500),
    notes                TEXT,
    metadata             JSONB NOT NULL DEFAULT '{}'::jsonb,
    version              BIGINT NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by           UUID,
    updated_by           UUID,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, reference),
    CONSTRAINT chk_rtv_status CHECK (status IN ('PENDING', 'SHIPPED', 'IN_PROGRESS', 'COMPLETE', 'CANCELLED')),
    CONSTRAINT chk_rtv_resolution CHECK (resolution_type IN ('REPLACEMENT', 'REFUND', 'CREDIT_NOTE', 'MIXED')),
    CONSTRAINT fk_rtv_supplier FOREIGN KEY (tenant_id, supplier_id)
        REFERENCES companies(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_rtv_po FOREIGN KEY (tenant_id, purchase_order_id)
        REFERENCES purchase_orders(tenant_id, id) ON DELETE SET NULL
);

CREATE INDEX idx_rtv_tenant_status ON purchase_return_orders(tenant_id, status);
CREATE INDEX idx_rtv_supplier ON purchase_return_orders(tenant_id, supplier_id);
CREATE INDEX idx_rtv_po ON purchase_return_orders(tenant_id, purchase_order_id);

CREATE TABLE purchase_return_line_items (
    id                          UUID PRIMARY KEY,
    tenant_id                   UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    purchase_return_order_id    UUID NOT NULL,
    stock_item_id               UUID NOT NULL,
    part_id                     UUID NOT NULL,
    supplier_part_id            UUID,
    purchase_order_line_item_id UUID,
    source_return_order_line_id UUID,
    quantity                    NUMERIC(19, 4) NOT NULL,
    unit_debit_price            NUMERIC(19, 6) NOT NULL DEFAULT 0,
    expected_replacement_qty    NUMERIC(19, 4) NOT NULL DEFAULT 0,
    replacement_received_qty    NUMERIC(19, 4) NOT NULL DEFAULT 0,
    reason                      VARCHAR(250),
    notes                       VARCHAR(500),
    metadata                    JSONB NOT NULL DEFAULT '{}'::jsonb,
    version                     BIGINT NOT NULL DEFAULT 0,
    created_at                  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at                  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by                  UUID,
    updated_by                  UUID,
    UNIQUE (tenant_id, id),
    CONSTRAINT chk_rtv_line_qty CHECK (quantity > 0),
    CONSTRAINT chk_rtv_line_price CHECK (unit_debit_price >= 0),
    CONSTRAINT chk_rtv_line_repl CHECK (
        expected_replacement_qty >= 0
        AND expected_replacement_qty <= quantity
        AND replacement_received_qty >= 0
        AND replacement_received_qty <= expected_replacement_qty
    ),
    CONSTRAINT fk_rtv_line_rtv FOREIGN KEY (tenant_id, purchase_return_order_id)
        REFERENCES purchase_return_orders(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_rtv_line_stock FOREIGN KEY (tenant_id, stock_item_id)
        REFERENCES stock_items(tenant_id, id),
    CONSTRAINT fk_rtv_line_part FOREIGN KEY (tenant_id, part_id)
        REFERENCES parts(tenant_id, id),
    CONSTRAINT fk_rtv_line_sp FOREIGN KEY (tenant_id, supplier_part_id)
        REFERENCES supplier_parts(tenant_id, id) ON DELETE SET NULL,
    CONSTRAINT fk_rtv_line_po_line FOREIGN KEY (tenant_id, purchase_order_line_item_id)
        REFERENCES purchase_order_line_items(tenant_id, id) ON DELETE SET NULL,
    CONSTRAINT fk_rtv_line_rma_line FOREIGN KEY (tenant_id, source_return_order_line_id)
        REFERENCES return_order_line_items(tenant_id, id) ON DELETE SET NULL
);

CREATE INDEX idx_rtv_lines_rtv ON purchase_return_line_items(tenant_id, purchase_return_order_id);
CREATE INDEX idx_rtv_lines_stock ON purchase_return_line_items(tenant_id, stock_item_id);
CREATE INDEX idx_rtv_lines_rma_line ON purchase_return_line_items(tenant_id, source_return_order_line_id);

CREATE TABLE purchase_return_settlements (
    id                       UUID PRIMARY KEY,
    tenant_id                UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    purchase_return_order_id UUID NOT NULL,
    settlement_type          VARCHAR(32) NOT NULL,
    amount                   NUMERIC(19, 4) NOT NULL,
    currency                 VARCHAR(3) NOT NULL DEFAULT 'USD',
    payment_method           VARCHAR(32) NOT NULL DEFAULT 'BANK_TRANSFER',
    reference                VARCHAR(128),
    settled_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    remaining_credit_amount  NUMERIC(19, 4),
    notes                    VARCHAR(500),
    metadata                 JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by               UUID,
    updated_by               UUID,
    UNIQUE (tenant_id, id),
    CONSTRAINT chk_rtv_settle_type CHECK (settlement_type IN ('SUPPLIER_REFUND', 'SUPPLIER_CREDIT_NOTE')),
    CONSTRAINT chk_rtv_settle_amount CHECK (amount > 0),
    CONSTRAINT chk_rtv_settle_method CHECK (payment_method IN ('CASH', 'BANK_TRANSFER', 'CHECK', 'CREDIT_NOTE', 'OTHER')),
    CONSTRAINT fk_rtv_settle_rtv FOREIGN KEY (tenant_id, purchase_return_order_id)
        REFERENCES purchase_return_orders(tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_rtv_settle_rtv ON purchase_return_settlements(tenant_id, purchase_return_order_id);

-- 5. Seed RTV sequence for all existing tenants
INSERT INTO reference_sequences (id, tenant_id, sequence_key, prefix, padding, next_value, created_at, updated_at, metadata)
SELECT gen_random_uuid(), t.id, 'RTV', 'RTV-', 4, 1, NOW(), NOW(), '{}'::jsonb
FROM tenants t
WHERE NOT EXISTS (
    SELECT 1 FROM reference_sequences rs WHERE rs.tenant_id = t.id AND rs.sequence_key = 'RTV'
);
