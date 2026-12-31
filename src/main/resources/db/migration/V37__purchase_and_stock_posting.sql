-- Net value of the packs received so far. NULL when none, or when received before this change.
ALTER TABLE purchase_order_line_items ADD COLUMN received_value NUMERIC(19, 2);

-- Extra costs become payable when the first goods arrive. NULL until then.
-- CHARGE_TO_PROFIT is the only treatment today; adding the cost to stock would be a second value.
ALTER TABLE purchase_order_extra_lines
    ADD COLUMN charged_amount NUMERIC(19, 2),
    ADD COLUMN cost_treatment VARCHAR(32) NOT NULL DEFAULT 'CHARGE_TO_PROFIT',
    ADD CONSTRAINT chk_poe_treatment CHECK (cost_treatment IN ('CHARGE_TO_PROFIT'));
UPDATE purchase_order_extra_lines e SET charged_amount = ROUND(e.quantity * e.unit_price, 2)
WHERE EXISTS (SELECT 1 FROM purchase_order_line_items l
              WHERE l.tenant_id = e.tenant_id AND l.purchase_order_id = e.purchase_order_id AND l.received > 0);

-- Where a lot came from. When a missing cost is entered later, it decides the account on the other side.
ALTER TABLE stock_items
    ADD COLUMN origin VARCHAR(24),
    ADD CONSTRAINT chk_stock_items_origin CHECK (origin IN ('FOUND', 'OWNER', 'CUSTOMER_RETURN'));
