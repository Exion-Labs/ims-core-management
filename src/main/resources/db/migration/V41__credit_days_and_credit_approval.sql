-- Credit days are counted from the latest delivery. due_from_delivery marks the orders whose due date follows it,
-- so an order created before this version keeps the due date that the customer or supplier already knows.
ALTER TABLE sales_orders
    ADD COLUMN last_delivery_date      DATE,
    ADD COLUMN due_from_delivery       BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN credit_approved_amount  NUMERIC(19, 2),
    ADD COLUMN credit_approved_by      UUID,
    ADD COLUMN credit_approved_by_name VARCHAR(255),
    ADD COLUMN credit_approved_at      TIMESTAMPTZ,
    ADD COLUMN credit_approval_reason  VARCHAR(500),
    ADD CONSTRAINT chk_so_credit_approval CHECK (
        credit_approved_amount IS NULL
        OR (credit_approved_amount > 0 AND credit_approved_at IS NOT NULL AND credit_approval_reason IS NOT NULL));

ALTER TABLE purchase_orders
    ADD COLUMN last_delivery_date DATE,
    ADD COLUMN due_from_delivery  BOOLEAN NOT NULL DEFAULT FALSE;

-- GREATEST ignores nulls. The ledger is the only record of the date on which services were delivered.
UPDATE sales_orders so
SET last_delivery_date = GREATEST(
        so.shipment_date,
        (SELECT MAX(s.shipment_date)
         FROM sales_order_shipments s
         WHERE s.tenant_id = so.tenant_id AND s.sales_order_id = so.id),
        (SELECT MAX(j.accounting_date)
         FROM gl_journals j
         WHERE j.tenant_id = so.tenant_id AND j.source_id = so.id AND j.event_type = 'SERVICES_DELIVERED'))
WHERE EXISTS (SELECT 1
              FROM sales_order_line_items l
              WHERE l.tenant_id = so.tenant_id AND l.sales_order_id = so.id AND l.shipped > 0);

-- complete_date is used only without a ledger entry, because closing the remaining quantity also sets it.
UPDATE purchase_orders po
SET last_delivery_date = COALESCE(
        (SELECT MAX(j.accounting_date)
         FROM gl_journals j
         WHERE j.tenant_id = po.tenant_id AND j.source_id = po.id AND j.event_type = 'GOODS_RECEIVED'),
        po.complete_date)
WHERE EXISTS (SELECT 1
              FROM purchase_order_line_items l
              WHERE l.tenant_id = po.tenant_id AND l.purchase_order_id = po.id AND l.received > 0);

-- The due date of an unplaced purchase order was provisional: placing the order recalculated it.
UPDATE purchase_orders
SET due_from_delivery = TRUE,
    due_date          = NULL
WHERE issue_date IS NULL
  AND status IN ('PENDING', 'ON_HOLD')
  AND payment_terms IN ('NET_15', 'NET_30', 'NET_60');

-- Approving an order above the credit limit needs its own permission.
-- Existing Administrator roles receive it; other roles do not change.
UPDATE roles
SET permissions = permissions || '["ORDER:CREDIT_APPROVE"]'::jsonb
WHERE system_role = TRUE
  AND name = 'Administrator'
  AND NOT (permissions ? 'ORDER:CREDIT_APPROVE');
