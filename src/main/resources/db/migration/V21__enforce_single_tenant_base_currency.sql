-- Enforce single base currency per tenant: normalize all tenant records to their tenant's base_currency
-- and disable MULTI_CURRENCY plan features / overrides.

UPDATE companies c
SET default_currency = t.base_currency
FROM tenants t
WHERE c.tenant_id = t.id AND c.default_currency <> t.base_currency;

UPDATE supplier_parts sp
SET currency = t.base_currency
FROM tenants t
WHERE sp.tenant_id = t.id AND sp.currency <> t.base_currency;

UPDATE supplier_price_breaks spb
SET currency = t.base_currency
FROM tenants t
WHERE spb.tenant_id = t.id AND spb.currency <> t.base_currency;

UPDATE stock_items si
SET currency = t.base_currency
FROM tenants t
WHERE si.tenant_id = t.id AND si.currency IS NOT NULL AND si.currency <> t.base_currency;

UPDATE purchase_orders po
SET currency = t.base_currency
FROM tenants t
WHERE po.tenant_id = t.id AND po.currency <> t.base_currency;

UPDATE purchase_order_line_items pol
SET currency = t.base_currency
FROM tenants t
WHERE pol.tenant_id = t.id AND pol.currency <> t.base_currency;

UPDATE purchase_order_extra_lines poe
SET currency = t.base_currency
FROM tenants t
WHERE poe.tenant_id = t.id AND poe.currency <> t.base_currency;

UPDATE purchase_order_payments pop
SET currency = t.base_currency
FROM tenants t
WHERE pop.tenant_id = t.id AND pop.currency <> t.base_currency;

UPDATE purchase_return_orders rtv
SET currency = t.base_currency
FROM tenants t
WHERE rtv.tenant_id = t.id AND rtv.currency <> t.base_currency;

UPDATE purchase_return_settlements rtvs
SET currency = t.base_currency
FROM tenants t
WHERE rtvs.tenant_id = t.id AND rtvs.currency <> t.base_currency;

UPDATE sales_orders so
SET currency = t.base_currency
FROM tenants t
WHERE so.tenant_id = t.id AND so.currency <> t.base_currency;

UPDATE sales_order_line_items sol
SET sale_price_currency = t.base_currency
FROM tenants t
WHERE sol.tenant_id = t.id AND sol.sale_price_currency IS NOT NULL AND sol.sale_price_currency <> t.base_currency;

UPDATE sales_order_payments sop
SET currency = t.base_currency
FROM tenants t
WHERE sop.tenant_id = t.id AND sop.currency <> t.base_currency;

UPDATE customer_payment_receipts cpr
SET currency = t.base_currency
FROM tenants t
WHERE cpr.tenant_id = t.id AND cpr.currency <> t.base_currency;

UPDATE return_orders ro
SET currency = t.base_currency
FROM tenants t
WHERE ro.tenant_id = t.id AND ro.currency <> t.base_currency;

UPDATE return_order_settlements ros
SET currency = t.base_currency
FROM tenants t
WHERE ros.tenant_id = t.id AND ros.currency <> t.base_currency;

DELETE FROM plan_features WHERE feature_key = 'MULTI_CURRENCY';

UPDATE tenant_feature_overrides
SET enabled = FALSE,
    reason = 'Single-currency-per-tenant enforced'
WHERE feature_key = 'MULTI_CURRENCY';
