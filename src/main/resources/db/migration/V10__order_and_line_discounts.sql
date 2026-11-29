-- V10__order_and_line_discounts.sql
-- Story 1: Purchase & Sales Discounts (line % discounts, order-level %/fixed discounts, 6-decimal stock purchase price)

ALTER TABLE purchase_orders
    ADD COLUMN discount_type VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD COLUMN discount_value NUMERIC(19, 6) NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_po_discount_type CHECK (discount_type IN ('NONE', 'PERCENT', 'FIXED')),
    ADD CONSTRAINT chk_po_discount_value CHECK (discount_value >= 0 AND (discount_type <> 'PERCENT' OR discount_value <= 100));

ALTER TABLE purchase_order_line_items
    ADD COLUMN discount_percent NUMERIC(7, 4) NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_po_line_discount_percent CHECK (discount_percent >= 0 AND discount_percent <= 100);

ALTER TABLE sales_orders
    ADD COLUMN discount_type VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD COLUMN discount_value NUMERIC(19, 6) NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_so_discount_type CHECK (discount_type IN ('NONE', 'PERCENT', 'FIXED')),
    ADD CONSTRAINT chk_so_discount_value CHECK (discount_value >= 0 AND (discount_type <> 'PERCENT' OR discount_value <= 100));

ALTER TABLE sales_order_line_items
    ADD COLUMN discount_percent NUMERIC(7, 4) NOT NULL DEFAULT 0,
    ADD CONSTRAINT chk_so_line_discount_percent CHECK (discount_percent >= 0 AND discount_percent <= 100);

ALTER TABLE stock_items
    ALTER COLUMN purchase_price TYPE NUMERIC(19, 6);
