-- Cash, bank, and clearing accounts. Each one has its own ledger account.
CREATE TABLE money_accounts (
    id            UUID PRIMARY KEY,
    tenant_id     UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name          VARCHAR(150) NOT NULL,
    kind          VARCHAR(16) NOT NULL,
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
    CONSTRAINT fk_money_account_gl FOREIGN KEY (tenant_id, gl_account_id) REFERENCES gl_accounts(tenant_id, id),
    CONSTRAINT chk_money_account_kind CHECK (kind IN ('CASH', 'BANK', 'CLEARING'))
);

-- Required for money movements once the books have started. Earlier payments stay blank.
ALTER TABLE customer_payment_receipts ADD COLUMN money_account_id UUID,
    ADD CONSTRAINT fk_cpr_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id);
ALTER TABLE sales_order_payments ADD COLUMN money_account_id UUID,
    ADD CONSTRAINT fk_sop_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id);
ALTER TABLE purchase_order_payments ADD COLUMN money_account_id UUID,
    ADD CONSTRAINT fk_pop_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id);
ALTER TABLE return_order_settlements ADD COLUMN money_account_id UUID,
    ADD CONSTRAINT fk_ros_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id);
ALTER TABLE purchase_return_settlements ADD COLUMN money_account_id UUID,
    ADD CONSTRAINT fk_prs_money_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts(tenant_id, id);

-- Credit fixed when the goods are received, so later changes to the sales order cannot move it by a cent.
ALTER TABLE return_order_line_items ADD COLUMN credit_amount NUMERIC(19, 2);

-- The restocking fee already recorded as income. NULL marks an older return whose fee was recorded before this change.
ALTER TABLE return_orders ADD COLUMN recognized_fee NUMERIC(19, 2);
UPDATE return_orders ro SET recognized_fee = 0
WHERE ro.status <> 'COMPLETE'
  AND NOT EXISTS (SELECT 1 FROM return_order_settlements s
                  WHERE s.tenant_id = ro.tenant_id AND s.return_order_id = ro.id AND NOT s.voided);
