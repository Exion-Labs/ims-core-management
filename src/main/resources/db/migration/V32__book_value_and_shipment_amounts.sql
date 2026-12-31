-- Value of each stock lot in whole cents. NULL means the cost is unknown.
ALTER TABLE stock_items ADD COLUMN book_value NUMERIC(19, 2);
UPDATE stock_items SET book_value = ROUND(quantity * purchase_price, 2) WHERE purchase_price IS NOT NULL;
ALTER TABLE stock_items
    ADD CONSTRAINT chk_stock_items_book_value CHECK ((book_value IS NULL) = (purchase_price IS NULL));

-- Net revenue and cost of each shipped quantity, fixed at shipment. NULL on shipments made before this change.
ALTER TABLE sales_order_allocations
    ADD COLUMN net_revenue NUMERIC(19, 2),
    ADD COLUMN cost_amount NUMERIC(19, 2);
ALTER TABLE sales_order_line_items ADD COLUMN delivered_revenue NUMERIC(19, 2);

-- Amounts are now used in whole cents, so a fraction of a cent of unused credit can no longer be spent.
UPDATE customer_payment_receipts SET unapplied_amount = TRUNC(unapplied_amount, 2)
WHERE unapplied_amount <> TRUNC(unapplied_amount, 2);
UPDATE return_order_settlements SET remaining_credit_amount = TRUNC(remaining_credit_amount, 2)
WHERE remaining_credit_amount <> TRUNC(remaining_credit_amount, 2);
UPDATE purchase_return_settlements SET remaining_credit_amount = TRUNC(remaining_credit_amount, 2)
WHERE remaining_credit_amount <> TRUNC(remaining_credit_amount, 2);
