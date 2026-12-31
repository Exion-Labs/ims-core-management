-- Double-entry ledger. It stays unused for a tenant until its books are started.
CREATE TABLE accounting_settings (
    id                         UUID PRIMARY KEY,
    tenant_id                  UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    financial_year_start_month INT NOT NULL DEFAULT 4,
    vat_registered             BOOLEAN,
    books_start_date           DATE,
    closed_through_date        DATE,
    activated_at               TIMESTAMPTZ,
    activated_by               UUID,
    metadata                   JSONB NOT NULL DEFAULT '{}'::jsonb,
    version                    BIGINT NOT NULL DEFAULT 0,
    created_at                 TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at                 TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by                 UUID,
    updated_by                 UUID,
    UNIQUE (tenant_id),
    CONSTRAINT chk_accounting_year_month CHECK (financial_year_start_month BETWEEN 1 AND 12),
    -- VAT is not separated yet, so a tenant registered for VAT (or that has not answered) cannot start its books.
    CONSTRAINT chk_accounting_activation CHECK (
        activated_at IS NULL OR (books_start_date IS NOT NULL AND vat_registered IS NOT NULL AND NOT vat_registered))
);

CREATE TABLE gl_accounts (
    id           UUID PRIMARY KEY,
    tenant_id    UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    code         VARCHAR(20) NOT NULL,
    name         VARCHAR(150) NOT NULL,
    account_type VARCHAR(16) NOT NULL,
    role         VARCHAR(40),
    active       BOOLEAN NOT NULL DEFAULT TRUE,
    metadata     JSONB NOT NULL DEFAULT '{}'::jsonb,
    version      BIGINT NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by   UUID,
    updated_by   UUID,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, code),
    UNIQUE (tenant_id, role),
    CONSTRAINT chk_gl_account_type CHECK (account_type IN ('ASSET', 'LIABILITY', 'EQUITY', 'INCOME', 'EXPENSE'))
);

-- line_count and total_amount are fixed when the journal is created, so lines cannot be added to it later.
CREATE TABLE gl_journals (
    id                  UUID PRIMARY KEY,
    tenant_id           UUID NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    accounting_date     DATE NOT NULL,
    event_type          VARCHAR(40) NOT NULL,
    source_type         VARCHAR(40) NOT NULL,
    source_id           UUID NOT NULL,
    event_key           VARCHAR(200) NOT NULL,
    description         VARCHAR(500) NOT NULL,
    line_count          INT NOT NULL,
    total_amount        NUMERIC(19, 2) NOT NULL,
    reverses_journal_id UUID,
    metadata            JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by          UUID,
    updated_by          UUID,
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, event_key),
    UNIQUE (tenant_id, reverses_journal_id),
    CONSTRAINT fk_gl_journal_reverses FOREIGN KEY (tenant_id, reverses_journal_id) REFERENCES gl_journals(tenant_id, id),
    CONSTRAINT chk_gl_journal_totals CHECK (line_count >= 2 AND total_amount > 0)
);

CREATE TABLE gl_journal_lines (
    id                 UUID PRIMARY KEY,
    tenant_id          UUID NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    journal_id         UUID NOT NULL,
    account_id         UUID NOT NULL,
    debit              NUMERIC(19, 2) NOT NULL,
    credit             NUMERIC(19, 2) NOT NULL,
    partner_id         UUID,
    order_id           UUID, -- a sales order or a purchase order
    cash_flow_category VARCHAR(16),
    metadata           JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by         UUID,
    updated_by         UUID,
    CONSTRAINT fk_gl_line_journal FOREIGN KEY (tenant_id, journal_id) REFERENCES gl_journals(tenant_id, id),
    CONSTRAINT fk_gl_line_account FOREIGN KEY (tenant_id, account_id) REFERENCES gl_accounts(tenant_id, id),
    CONSTRAINT fk_gl_line_partner FOREIGN KEY (tenant_id, partner_id) REFERENCES companies(tenant_id, id),
    CONSTRAINT chk_gl_line_side CHECK ((debit > 0 AND credit = 0) OR (credit > 0 AND debit = 0)),
    CONSTRAINT chk_gl_line_cash_flow CHECK (cash_flow_category IN ('OPERATING', 'INVESTING', 'FINANCING'))
);

CREATE INDEX idx_gl_journals_date ON gl_journals (tenant_id, accounting_date);
CREATE INDEX idx_gl_journals_source ON gl_journals (tenant_id, source_type, source_id);
CREATE INDEX idx_gl_lines_journal ON gl_journal_lines (tenant_id, journal_id);
CREATE INDEX idx_gl_lines_account ON gl_journal_lines (tenant_id, account_id, journal_id);
CREATE INDEX idx_gl_lines_partner ON gl_journal_lines (tenant_id, partner_id, account_id);
CREATE INDEX idx_gl_lines_order ON gl_journal_lines (tenant_id, order_id, account_id);

CREATE FUNCTION prevent_ledger_mutation() RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'Posted ledger entries cannot be changed or deleted. Post a reversal instead.';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_gl_journals_immutable BEFORE UPDATE OR DELETE ON gl_journals
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();
CREATE TRIGGER trg_gl_journal_lines_immutable BEFORE UPDATE OR DELETE ON gl_journal_lines
    FOR EACH ROW EXECUTE FUNCTION prevent_ledger_mutation();

-- Runs at commit, when all lines of the journal exist.
CREATE FUNCTION check_ledger_balance() RETURNS TRIGGER AS $$
DECLARE
    checked_id UUID;
    j gl_journals%ROWTYPE;
    lines INT;
    debits NUMERIC;
    credits NUMERIC;
BEGIN
    IF TG_TABLE_NAME = 'gl_journals' THEN
        checked_id := NEW.id;
    ELSE
        checked_id := NEW.journal_id;
    END IF;
    SELECT * INTO j FROM gl_journals WHERE tenant_id = NEW.tenant_id AND id = checked_id;
    SELECT COUNT(*), COALESCE(SUM(debit), 0), COALESCE(SUM(credit), 0) INTO lines, debits, credits
    FROM gl_journal_lines WHERE tenant_id = NEW.tenant_id AND journal_id = checked_id;
    IF lines <> j.line_count OR debits <> j.total_amount OR credits <> j.total_amount THEN
        RAISE EXCEPTION 'Journal % is not balanced: % lines, debits %, credits %', checked_id, lines, debits, credits
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

CREATE CONSTRAINT TRIGGER trg_gl_journals_balanced AFTER INSERT ON gl_journals
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_ledger_balance();
CREATE CONSTRAINT TRIGGER trg_gl_journal_lines_balanced AFTER INSERT ON gl_journal_lines
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_ledger_balance();
