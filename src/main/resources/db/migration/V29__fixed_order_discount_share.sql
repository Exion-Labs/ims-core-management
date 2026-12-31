-- Share of a fixed order discount saved per line once goods have moved, so that later line
-- changes cannot alter the price of goods already shipped or received.
-- NULL means the share has not been fixed; it is set on the first line change after movement.
ALTER TABLE sales_order_line_items
    ADD COLUMN order_discount_per_unit NUMERIC(24, 10),
    ADD COLUMN order_discount_units    NUMERIC(19, 6),
    ADD CONSTRAINT chk_soli_order_discount_share CHECK (
        (order_discount_per_unit IS NULL AND order_discount_units IS NULL)
        OR (order_discount_per_unit >= 0 AND order_discount_units >= 0));

ALTER TABLE purchase_order_line_items
    ADD COLUMN order_discount_per_unit NUMERIC(24, 10),
    ADD COLUMN order_discount_units    NUMERIC(19, 6),
    ADD CONSTRAINT chk_poli_order_discount_share CHECK (
        (order_discount_per_unit IS NULL AND order_discount_units IS NULL)
        OR (order_discount_per_unit >= 0 AND order_discount_units >= 0));
