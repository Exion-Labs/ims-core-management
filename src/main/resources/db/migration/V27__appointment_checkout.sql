-- Story 12, Phase 3: appointment checkout.

-- One shared customer record per tenant holds the bills of walk-in guests.
ALTER TABLE companies ADD COLUMN walk_in BOOLEAN NOT NULL DEFAULT FALSE;
CREATE UNIQUE INDEX uq_companies_tenant_walk_in ON companies (tenant_id) WHERE walk_in;

-- Salons sell retail goods, so they need returns. Only the untouched vertical default is changed.
UPDATE tenant_feature_overrides
SET enabled = TRUE
WHERE feature_key = 'RETURNS'
  AND enabled = FALSE
  AND reason = 'Vertical default for SALON';
