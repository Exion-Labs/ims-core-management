-- Recording expenses and money needs FINANCE:POST. Setup, credit notes, and the closed date need FINANCE:ADMIN.
-- Existing Administrator roles receive both; other roles do not change.
UPDATE roles SET permissions = permissions || '["FINANCE:POST"]'::jsonb
WHERE system_role = TRUE AND name = 'Administrator' AND NOT (permissions ? 'FINANCE:POST');
UPDATE roles SET permissions = permissions || '["FINANCE:ADMIN"]'::jsonb
WHERE system_role = TRUE AND name = 'Administrator' AND NOT (permissions ? 'FINANCE:ADMIN');

-- Off on every plan. It is switched on for one tenant at a time.
INSERT INTO plan_features (id, plan_id, feature_key, enabled, limit_value)
SELECT gen_random_uuid(), p.id, 'ACCOUNTING', FALSE, NULL FROM plans p
WHERE NOT EXISTS (SELECT 1 FROM plan_features pf WHERE pf.plan_id = p.id AND pf.feature_key = 'ACCOUNTING');

-- The account that payment forms select first for each payment method.
CREATE TABLE money_account_defaults (
    id               UUID PRIMARY KEY,
    tenant_id        UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    payment_method   VARCHAR(32) NOT NULL,
    money_account_id UUID NOT NULL,
    metadata         JSONB NOT NULL DEFAULT '{}'::jsonb,
    version          BIGINT NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by       UUID,
    updated_by       UUID,
    UNIQUE (tenant_id, payment_method),
    CONSTRAINT fk_mad_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id),
    CONSTRAINT chk_mad_method CHECK (payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'OTHER'))
);

-- Equipment is a category whose ledger account is an asset, so buying it is recorded like any other cost.
CREATE TABLE expense_categories (
    id            UUID PRIMARY KEY,
    tenant_id     UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name          VARCHAR(150) NOT NULL,
    gl_account_id UUID NOT NULL,
    active        BOOLEAN NOT NULL DEFAULT TRUE,
    metadata      JSONB NOT NULL DEFAULT '{}'::jsonb,
    version       BIGINT NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by    UUID,
    updated_by    UUID,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, name),
    UNIQUE (tenant_id, gl_account_id),
    CONSTRAINT fk_expense_category_gl FOREIGN KEY (tenant_id, gl_account_id) REFERENCES gl_accounts(tenant_id, id)
);

CREATE TABLE expenses (
    id               UUID PRIMARY KEY,
    tenant_id        UUID NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    category_id      UUID NOT NULL,
    expense_date     DATE NOT NULL,
    amount           NUMERIC(19, 2) NOT NULL,
    payee            VARCHAR(150),
    description      VARCHAR(500),
    opening          BOOLEAN NOT NULL DEFAULT FALSE, -- owed before the books started
    money_account_id UUID,                           -- null while unpaid
    paid_on          DATE,
    voided           BOOLEAN NOT NULL DEFAULT FALSE,
    voided_at        TIMESTAMPTZ,
    void_reason      VARCHAR(250),
    metadata         JSONB NOT NULL DEFAULT '{}'::jsonb,
    version          BIGINT NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by       UUID,
    updated_by       UUID,
    CONSTRAINT fk_expense_category FOREIGN KEY (tenant_id, category_id) REFERENCES expense_categories(tenant_id, id),
    CONSTRAINT fk_expense_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id),
    CONSTRAINT chk_expense_amount CHECK (amount > 0),
    CONSTRAINT chk_expense_paid CHECK ((money_account_id IS NULL) = (paid_on IS NULL))
);
CREATE INDEX idx_expenses_date ON expenses (tenant_id, expense_date);
CREATE INDEX idx_expenses_unpaid ON expenses (tenant_id) WHERE paid_on IS NULL AND NOT voided;

CREATE TABLE money_movements (
    id               UUID PRIMARY KEY,
    tenant_id        UUID NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    movement_type    VARCHAR(24) NOT NULL,
    movement_date    DATE NOT NULL,
    amount           NUMERIC(19, 2) NOT NULL,
    interest_amount  NUMERIC(19, 2) NOT NULL DEFAULT 0,
    money_account_id UUID NOT NULL,
    to_account_id    UUID,
    description      VARCHAR(500),
    voided           BOOLEAN NOT NULL DEFAULT FALSE,
    voided_at        TIMESTAMPTZ,
    void_reason      VARCHAR(250),
    metadata         JSONB NOT NULL DEFAULT '{}'::jsonb,
    version          BIGINT NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by       UUID,
    updated_by       UUID,
    CONSTRAINT fk_movement_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id),
    CONSTRAINT fk_movement_to_account FOREIGN KEY (tenant_id, to_account_id) REFERENCES money_accounts(tenant_id, id),
    CONSTRAINT chk_movement_amounts CHECK (amount >= 0 AND interest_amount >= 0 AND amount + interest_amount > 0),
    CONSTRAINT chk_movement_interest CHECK (interest_amount = 0 OR movement_type = 'LOAN_REPAID'),
    CONSTRAINT chk_movement_to_account CHECK (
        (movement_type IN ('TRANSFER', 'CHECK_CLEARED')) = (to_account_id IS NOT NULL) AND to_account_id IS DISTINCT FROM money_account_id)
);
CREATE INDEX idx_money_movements_date ON money_movements (tenant_id, movement_date);

-- A credit note reduces a delivered order. It is kept as a receipt without money, so any part above the balance due
-- becomes credit that the customer can use or have paid back.
ALTER TABLE customer_payment_receipts DROP CONSTRAINT chk_cpr_method;
ALTER TABLE customer_payment_receipts
    ADD COLUMN credit_note_order_id UUID,
    ADD CONSTRAINT chk_cpr_method CHECK (payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'OTHER', 'CREDIT_NOTE')),
    ADD CONSTRAINT chk_cpr_credit_note CHECK ((payment_method = 'CREDIT_NOTE') = (credit_note_order_id IS NOT NULL)),
    ADD CONSTRAINT fk_cpr_credit_note_order FOREIGN KEY (tenant_id, credit_note_order_id) REFERENCES sales_orders(tenant_id, id);
CREATE INDEX idx_cpr_credit_note_order ON customer_payment_receipts (tenant_id, credit_note_order_id) WHERE credit_note_order_id IS NOT NULL;

ALTER TABLE sales_order_payments
    DROP CONSTRAINT chk_sop_method,
    ADD CONSTRAINT chk_sop_method CHECK (payment_method IN
        ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'STORE_CREDIT', 'CUSTOMER_ADVANCE', 'RMA_OFFSET', 'OTHER', 'CREDIT_NOTE'));

-- Unused credit paid back to the customer.
CREATE TABLE customer_receipt_refunds (
    id               UUID PRIMARY KEY,
    tenant_id        UUID NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    receipt_id       UUID NOT NULL,
    amount           NUMERIC(19, 4) NOT NULL,
    currency         VARCHAR(3) NOT NULL,
    payment_method   VARCHAR(32) NOT NULL,
    reference        VARCHAR(128),
    notes            VARCHAR(500),
    money_account_id UUID,
    refunded_at      TIMESTAMPTZ NOT NULL,
    voided           BOOLEAN NOT NULL DEFAULT FALSE,
    voided_at        TIMESTAMPTZ,
    void_reason      VARCHAR(250),
    voided_by        UUID,
    metadata         JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by       UUID,
    updated_by       UUID,
    CONSTRAINT fk_crr_receipt FOREIGN KEY (tenant_id, receipt_id) REFERENCES customer_payment_receipts(tenant_id, id),
    CONSTRAINT fk_crr_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id),
    CONSTRAINT chk_crr_amount CHECK (amount > 0),
    CONSTRAINT chk_crr_method CHECK (payment_method IN ('CASH', 'CARD', 'BANK_TRANSFER', 'CHECK', 'OTHER'))
);
CREATE INDEX idx_crr_receipt ON customer_receipt_refunds (tenant_id, receipt_id);
