-- Story 5: Standardize all existing currency data and column defaults to LKR.

ALTER TABLE tenants ALTER COLUMN base_currency SET DEFAULT 'LKR';
UPDATE tenants SET base_currency = 'LKR' WHERE base_currency <> 'LKR';

UPDATE tenant_settings
SET setting_value = 'LKR', updated_at = NOW()
WHERE setting_key = 'org.base_currency' AND setting_value <> 'LKR';

ALTER TABLE exchange_rates ALTER COLUMN base_currency SET DEFAULT 'LKR';

ALTER TABLE companies ALTER COLUMN default_currency SET DEFAULT 'LKR';
UPDATE companies SET default_currency = 'LKR' WHERE default_currency <> 'LKR';

ALTER TABLE supplier_parts ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE supplier_parts SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE supplier_price_breaks ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE supplier_price_breaks SET currency = 'LKR' WHERE currency <> 'LKR';

UPDATE stock_items SET currency = 'LKR' WHERE currency IS NOT NULL AND currency <> 'LKR';

ALTER TABLE purchase_orders ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE purchase_orders SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE purchase_order_line_items ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE purchase_order_line_items SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE purchase_order_extra_lines ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE purchase_order_extra_lines SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE purchase_return_orders ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE purchase_return_orders SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE purchase_return_settlements ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE purchase_return_settlements SET currency = 'LKR' WHERE currency <> 'LKR';

UPDATE purchase_order_payments SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE sales_orders ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE sales_orders SET currency = 'LKR' WHERE currency <> 'LKR';

UPDATE sales_order_line_items SET sale_price_currency = 'LKR'
WHERE sale_price_currency IS NOT NULL AND sale_price_currency <> 'LKR';

ALTER TABLE return_orders ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE return_orders SET currency = 'LKR' WHERE currency <> 'LKR';

ALTER TABLE return_order_settlements ALTER COLUMN currency SET DEFAULT 'LKR';
UPDATE return_order_settlements SET currency = 'LKR' WHERE currency <> 'LKR';

UPDATE customer_payment_receipts SET currency = 'LKR' WHERE currency <> 'LKR';
UPDATE sales_order_payments SET currency = 'LKR' WHERE currency <> 'LKR';
