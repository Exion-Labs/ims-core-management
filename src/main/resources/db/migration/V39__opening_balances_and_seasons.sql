-- Balances that the user enters during setup. NULL means not entered, which is not the same as zero.
ALTER TABLE money_accounts ADD COLUMN opening_balance NUMERIC(19, 2);
ALTER TABLE accounting_settings
    ADD COLUMN opening_loans NUMERIC(19, 2),
    ADD COLUMN opening_equipment NUMERIC(19, 2),
    ADD CONSTRAINT chk_accounting_opening CHECK (opening_loans >= 0 AND opening_equipment >= 0);

-- The item sold, on lines for sales, sales returns, and cost of goods sold. Gross profit by item is read from it.
ALTER TABLE gl_journal_lines
    ADD COLUMN part_id UUID,
    ADD CONSTRAINT fk_gl_line_part FOREIGN KEY (tenant_id, part_id) REFERENCES parts(tenant_id, id);

-- Named date ranges used to compare one season with another in reports.
CREATE TABLE seasons (
    id         UUID PRIMARY KEY,
    tenant_id  UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name       VARCHAR(100) NOT NULL,
    start_date DATE NOT NULL,
    end_date   DATE NOT NULL,
    metadata   JSONB NOT NULL DEFAULT '{}'::jsonb,
    version    BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by UUID,
    updated_by UUID,
    UNIQUE (tenant_id, name),
    CONSTRAINT chk_season_dates CHECK (end_date >= start_date)
);
