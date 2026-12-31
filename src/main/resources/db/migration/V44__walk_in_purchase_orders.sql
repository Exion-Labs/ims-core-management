-- The person on a walk-in purchase. supplier_id refers to one shared supplier per tenant, which is separate from the
-- shared walk-in customer.
ALTER TABLE companies ADD COLUMN walk_in_supplier BOOLEAN NOT NULL DEFAULT FALSE;
CREATE UNIQUE INDEX uq_companies_tenant_walk_in_supplier ON companies (tenant_id) WHERE walk_in_supplier;

ALTER TABLE purchase_orders ADD COLUMN guest_name VARCHAR(150);
ALTER TABLE purchase_orders ADD COLUMN guest_phone VARCHAR(40);
