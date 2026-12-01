-- V12__order_payments_and_credit_application.sql
-- Story 3: Order Payments, B2B Credit Accounts, AR/AP Balances & Credit Ledger

-- 1. Partner Credit Controls & Default Payment Terms
ALTER TABLE companies
    ADD COLUMN default_payment_terms VARCHAR(24),
    ADD COLUMN credit_limit NUMERIC(19, 4),
    ADD COLUMN credit_hold BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN credit_hold_reason VARCHAR(250),
    ADD CONSTRAINT chk_company_default_terms CHECK (
        default_payment_terms IS NULL OR default_payment_terms IN ('DUE_ON_RECEIPT', 'NET_15', 'NET_30', 'NET_60')
    ),
    ADD CONSTRAINT chk_company_credit_limit CHECK (credit_limit IS NULL OR credit_limit >= 0);

-- 2. Order Payment Status, Terms & Due Dates
ALTER TABLE sales_orders
    ADD COLUMN payment_status VARCHAR(24) NOT NULL DEFAULT 'UNPAID',
    ADD COLUMN payment_terms VARCHAR(24) NOT NULL DEFAULT 'DUE_ON_RECEIPT',
    ADD COLUMN due_date DATE,
    ADD CONSTRAINT chk_so_payment_status CHECK (payment_status IN ('UNPAID', 'PARTIALLY_PAID', 'PAID')),
    ADD CONSTRAINT chk_so_payment_terms CHECK (payment_terms IN ('DUE_ON_RECEIPT', 'NET_15', 'NET_30', 'NET_60', 'CUSTOM'));

UPDATE sales_orders
SET due_date = COALESCE(order_date, created_at::date)
WHERE due_date IS NULL;

UPDATE sales_orders so
SET payment_status = 'PAID'
WHERE UPPER(so.status) <> 'CANCELLED'
  AND EXISTS (
      SELECT 1 FROM sales_order_line_items sol WHERE sol.sales_order_id = so.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM sales_order_line_items sol
      WHERE sol.sales_order_id = so.id
        AND sol.sale_price_currency IS NOT NULL
        AND UPPER(sol.sale_price_currency) <> UPPER(so.currency)
  )
  AND (
      SELECT CASE
          WHEN UPPER(COALESCE(so.discount_type, 'NONE')) = 'PERCENTAGE' THEN
              GREATEST(0, COALESCE(SUM(sol.quantity * COALESCE(sol.sale_price, 0) * (1 - COALESCE(sol.discount_percent, 0) / 100.0)), 0)
                  * (1 - COALESCE(so.discount_value, 0) / 100.0))
          WHEN UPPER(COALESCE(so.discount_type, 'NONE')) = 'FIXED' THEN
              GREATEST(0, COALESCE(SUM(sol.quantity * COALESCE(sol.sale_price, 0) * (1 - COALESCE(sol.discount_percent, 0) / 100.0)), 0)
                  - COALESCE(so.discount_value, 0))
          ELSE
              COALESCE(SUM(sol.quantity * COALESCE(sol.sale_price, 0) * (1 - COALESCE(sol.discount_percent, 0) / 100.0)), 0)
      END
      FROM sales_order_line_items sol
      WHERE sol.sales_order_id = so.id
  ) <= 0;

CREATE INDEX idx_so_payment_status ON sales_orders(tenant_id, payment_status);
CREATE INDEX idx_so_customer_payment ON sales_orders(tenant_id, customer_id, payment_status);
CREATE INDEX idx_so_due_date ON sales_orders(tenant_id, due_date);

ALTER TABLE purchase_orders
    ADD COLUMN payment_status VARCHAR(24) NOT NULL DEFAULT 'UNPAID',
    ADD COLUMN payment_terms VARCHAR(24) NOT NULL DEFAULT 'DUE_ON_RECEIPT',
    ADD COLUMN due_date DATE,
    ADD CONSTRAINT chk_po_payment_status CHECK (payment_status IN ('UNPAID', 'PARTIALLY_PAID', 'PAID')),
    ADD CONSTRAINT chk_po_payment_terms CHECK (payment_terms IN ('DUE_ON_RECEIPT', 'NET_15', 'NET_30', 'NET_60', 'CUSTOM'));

UPDATE purchase_orders
SET due_date = COALESCE(issue_date, created_at::date)
WHERE due_date IS NULL;

UPDATE purchase_orders po
SET payment_status = 'PAID'
WHERE UPPER(po.status) <> 'CANCELLED'
  AND (
      EXISTS (SELECT 1 FROM purchase_order_line_items pol WHERE pol.purchase_order_id = po.id)
      OR EXISTS (SELECT 1 FROM purchase_order_extra_lines poe WHERE poe.purchase_order_id = po.id)
  )
  AND NOT EXISTS (
      SELECT 1 FROM purchase_order_line_items pol
      WHERE pol.purchase_order_id = po.id
        AND UPPER(pol.currency) <> UPPER(po.currency)
  )
  AND NOT EXISTS (
      SELECT 1 FROM purchase_order_extra_lines poe
      WHERE poe.purchase_order_id = po.id
        AND UPPER(poe.currency) <> UPPER(po.currency)
  )
  AND (
      (
          SELECT CASE
              WHEN UPPER(COALESCE(po.discount_type, 'NONE')) = 'PERCENTAGE' THEN
                  GREATEST(0, COALESCE(SUM(pol.quantity * COALESCE(pol.unit_price, 0) * (1 - COALESCE(pol.discount_percent, 0) / 100.0)), 0)
                      * (1 - COALESCE(po.discount_value, 0) / 100.0))
              WHEN UPPER(COALESCE(po.discount_type, 'NONE')) = 'FIXED' THEN
                  GREATEST(0, COALESCE(SUM(pol.quantity * COALESCE(pol.unit_price, 0) * (1 - COALESCE(pol.discount_percent, 0) / 100.0)), 0)
                      - COALESCE(po.discount_value, 0))
              ELSE
                  COALESCE(SUM(pol.quantity * COALESCE(pol.unit_price, 0) * (1 - COALESCE(pol.discount_percent, 0) / 100.0)), 0)
          END
          FROM purchase_order_line_items pol
          WHERE pol.purchase_order_id = po.id
      ) + COALESCE((
          SELECT SUM(poe.quantity * COALESCE(poe.unit_price, 0))
          FROM purchase_order_extra_lines poe
          WHERE poe.purchase_order_id = po.id
      ), 0)
  ) <= 0;

CREATE INDEX idx_po_payment_status ON purchase_orders(tenant_id, payment_status);
CREATE INDEX idx_po_supplier_payment ON purchase_orders(tenant_id, supplier_id, payment_status);
CREATE INDEX idx_po_due_date ON purchase_orders(tenant_id, due_date);

-- 3. Extend Return Settlement Tables with Void Support & Balance Offset Types
ALTER TABLE return_order_settlements
    ADD COLUMN voided BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN voided_at TIMESTAMPTZ,
    ADD COLUMN void_reason VARCHAR(250),
    ADD COLUMN voided_by UUID;

ALTER TABLE return_order_settlements
    DROP CONSTRAINT IF EXISTS chk_ros_type,
    DROP CONSTRAINT IF EXISTS chk_ros_method,
    ADD CONSTRAINT chk_ros_type CHECK (
        settlement_type IN ('CUSTOMER_REFUND', 'CUSTOMER_PAYMENT', 'STORE_CREDIT', 'INVOICE_BALANCE_OFFSET')
    ),
    ADD CONSTRAINT chk_ros_method CHECK (
        payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'STORE_CREDIT', 'INVOICE_OFFSET', 'OTHER')
    );

CREATE INDEX idx_ros_unspent_credit
    ON return_order_settlements(tenant_id, return_order_id)
    WHERE remaining_credit_amount > 0 AND voided = FALSE;

ALTER TABLE purchase_return_settlements
    ADD COLUMN voided BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN voided_at TIMESTAMPTZ,
    ADD COLUMN void_reason VARCHAR(250),
    ADD COLUMN voided_by UUID;

ALTER TABLE purchase_return_settlements
    DROP CONSTRAINT IF EXISTS chk_rtv_settle_type,
    DROP CONSTRAINT IF EXISTS chk_rtv_settle_method,
    ADD CONSTRAINT chk_rtv_settle_type CHECK (
        settlement_type IN ('SUPPLIER_REFUND', 'SUPPLIER_CREDIT_NOTE', 'PO_BALANCE_OFFSET')
    ),
    ADD CONSTRAINT chk_rtv_settle_method CHECK (
        payment_method IN ('CASH', 'BANK_TRANSFER', 'CHECK', 'CREDIT_NOTE', 'PO_OFFSET', 'OTHER')
    );

CREATE INDEX idx_rtv_settle_unspent_credit
    ON purchase_return_settlements(tenant_id, purchase_return_order_id)
    WHERE remaining_credit_amount > 0 AND voided = FALSE;

-- 4. Lump-Sum Customer Payment Receipts (AR)
CREATE TABLE customer_payment_receipts (
    id               UUID PRIMARY KEY,
    tenant_id        UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    receipt_number   VARCHAR(64) NOT NULL,
    customer_id      UUID NOT NULL,
    amount           NUMERIC(19, 4) NOT NULL,
    unapplied_amount NUMERIC(19, 4) NOT NULL DEFAULT 0,
    currency         VARCHAR(3) NOT NULL,
    payment_method   VARCHAR(32) NOT NULL,
    reference        VARCHAR(128),
    received_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    notes            VARCHAR(500),
    voided           BOOLEAN NOT NULL DEFAULT FALSE,
    voided_at        TIMESTAMPTZ,
    void_reason      VARCHAR(250),
    voided_by        UUID,
    metadata         JSONB NOT NULL DEFAULT '{}'::jsonb,
    version          BIGINT NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by       UUID,
    updated_by       UUID,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, receipt_number),
    CONSTRAINT chk_cpr_amount CHECK (amount > 0),
    CONSTRAINT chk_cpr_unapplied CHECK (unapplied_amount >= 0 AND unapplied_amount <= amount),
    CONSTRAINT chk_cpr_method CHECK (payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'OTHER')),
    CONSTRAINT fk_cpr_customer FOREIGN KEY (tenant_id, customer_id)
        REFERENCES companies(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_cpr_customer ON customer_payment_receipts(tenant_id, customer_id);
CREATE INDEX idx_cpr_unapplied
    ON customer_payment_receipts(tenant_id, customer_id, currency)
    WHERE voided = FALSE AND unapplied_amount > 0;

-- 5. Sales Order Payments & Credit Applications
CREATE TABLE sales_order_payments (
    id                       UUID PRIMARY KEY,
    tenant_id                UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    sales_order_id           UUID NOT NULL,
    amount                   NUMERIC(19, 4) NOT NULL,
    currency                 VARCHAR(3) NOT NULL,
    payment_method           VARCHAR(32) NOT NULL,
    customer_receipt_id      UUID,
    source_rma_settlement_id UUID,
    reference                VARCHAR(128),
    paid_at                  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    notes                    VARCHAR(500),
    voided                   BOOLEAN NOT NULL DEFAULT FALSE,
    voided_at                TIMESTAMPTZ,
    void_reason              VARCHAR(250),
    voided_by                UUID,
    metadata                 JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by               UUID,
    updated_by               UUID,
    UNIQUE (tenant_id, id),
    CONSTRAINT chk_sop_amount CHECK (amount > 0),
    CONSTRAINT chk_sop_method CHECK (
        payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'STORE_CREDIT', 'CUSTOMER_ADVANCE', 'RMA_OFFSET', 'OTHER')
    ),
    CONSTRAINT fk_sop_so FOREIGN KEY (tenant_id, sales_order_id)
        REFERENCES sales_orders(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_sop_receipt FOREIGN KEY (tenant_id, customer_receipt_id)
        REFERENCES customer_payment_receipts(tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_sop_rma_settlement FOREIGN KEY (tenant_id, source_rma_settlement_id)
        REFERENCES return_order_settlements(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_sop_so ON sales_order_payments(tenant_id, sales_order_id);
CREATE INDEX idx_sop_receipt ON sales_order_payments(tenant_id, customer_receipt_id);
CREATE INDEX idx_sop_rma_settlement ON sales_order_payments(tenant_id, source_rma_settlement_id);

-- 6. Purchase Order Payments & Supplier Credit Note Applications
CREATE TABLE purchase_order_payments (
    id                       UUID PRIMARY KEY,
    tenant_id                UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    purchase_order_id        UUID NOT NULL,
    amount                   NUMERIC(19, 4) NOT NULL,
    currency                 VARCHAR(3) NOT NULL,
    payment_method           VARCHAR(32) NOT NULL,
    source_rtv_settlement_id UUID,
    reference                VARCHAR(128),
    paid_at                  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    notes                    VARCHAR(500),
    voided                   BOOLEAN NOT NULL DEFAULT FALSE,
    voided_at                TIMESTAMPTZ,
    void_reason              VARCHAR(250),
    voided_by                UUID,
    metadata                 JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at               TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by               UUID,
    updated_by               UUID,
    UNIQUE (tenant_id, id),
    CONSTRAINT chk_pop_amount CHECK (amount > 0),
    CONSTRAINT chk_pop_method CHECK (
        payment_method IN ('BANK_TRANSFER', 'CASH', 'CHECK', 'CARD', 'SUPPLIER_CREDIT_NOTE', 'RTV_OFFSET', 'OTHER')
    ),
    CONSTRAINT fk_pop_po FOREIGN KEY (tenant_id, purchase_order_id)
        REFERENCES purchase_orders(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pop_rtv_settlement FOREIGN KEY (tenant_id, source_rtv_settlement_id)
        REFERENCES purchase_return_settlements(tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_pop_po ON purchase_order_payments(tenant_id, purchase_order_id);
CREATE INDEX idx_pop_rtv_settlement ON purchase_order_payments(tenant_id, source_rtv_settlement_id);

-- 7. Seed RCPT sequence for all existing tenants
INSERT INTO reference_sequences (id, tenant_id, sequence_key, prefix, padding, next_value, created_at, updated_at, metadata)
SELECT gen_random_uuid(), t.id, 'RCPT', 'RCPT-', 4, 1, NOW(), NOW(), '{}'::jsonb
FROM tenants t
WHERE NOT EXISTS (
    SELECT 1 FROM reference_sequences rs WHERE rs.tenant_id = t.id AND rs.sequence_key = 'RCPT'
);

