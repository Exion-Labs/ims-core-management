-- Entries saved before the calculation rules changed. A user decides on each one; nothing is corrected here.
CREATE TABLE data_review_items (
    id              UUID PRIMARY KEY,
    tenant_id       UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    review_type     VARCHAR(40) NOT NULL,
    entity_id       UUID NOT NULL,
    suggested_price NUMERIC(19, 6),
    resolution      VARCHAR(16),
    note            VARCHAR(500),
    resolved_at     TIMESTAMPTZ,
    resolved_by     UUID,
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    version         BIGINT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by      UUID,
    updated_by      UUID,
    UNIQUE (tenant_id, review_type, entity_id),
    CONSTRAINT chk_data_review_resolution CHECK (
        (resolution IS NULL AND resolved_at IS NULL)
        OR (resolution IN ('CORRECT', 'KEEP') AND resolved_at IS NOT NULL AND note IS NOT NULL))
);

INSERT INTO data_review_items (id, tenant_id, review_type, entity_id)
SELECT gen_random_uuid(), so.tenant_id, 'CANCELLED_SALES_ORDER', so.id
FROM sales_orders so
WHERE so.status = 'CANCELLED'
  AND EXISTS (SELECT 1 FROM sales_order_line_items l
              WHERE l.tenant_id = so.tenant_id AND l.sales_order_id = so.id AND l.shipped > 0)
UNION ALL
SELECT gen_random_uuid(), po.tenant_id, 'CANCELLED_PURCHASE_ORDER', po.id
FROM purchase_orders po
WHERE po.status = 'CANCELLED'
  AND EXISTS (SELECT 1 FROM purchase_order_line_items l
              WHERE l.tenant_id = po.tenant_id AND l.purchase_order_id = po.id AND l.received > 0)
UNION ALL
SELECT gen_random_uuid(), tenant_id, 'SALES_LINE_PRICE', id
FROM sales_order_line_items WHERE sale_price IS NULL
UNION ALL
SELECT gen_random_uuid(), tenant_id, 'PURCHASE_LINE_PRICE', id
FROM purchase_order_line_items WHERE unit_price = 0
UNION ALL
SELECT gen_random_uuid(), tenant_id, 'PURCHASE_EXTRA_PRICE', id
FROM purchase_order_extra_lines WHERE unit_price = 0
UNION ALL
SELECT gen_random_uuid(), tenant_id, 'CUSTOMER_RETURN_PRICE', id
FROM return_order_line_items WHERE unit_credit_price = 0
UNION ALL
SELECT gen_random_uuid(), tenant_id, 'SUPPLIER_RETURN_PRICE', id
FROM purchase_return_line_items WHERE unit_debit_price = 0
UNION ALL
SELECT gen_random_uuid(), tenant_id, 'LOT_ZERO_COST', id
FROM stock_items WHERE purchase_price = 0 AND quantity > 0 AND customer_id IS NULL;

-- Merging used to keep the cost of the first lot. Replay the merges in order to find the weighted average.
-- Lots split from a merged lot copied its cost, so they receive the same average.
CREATE TEMP TABLE merged_cost (stock_item_id UUID PRIMARY KEY, unit_cost NUMERIC) ON COMMIT DROP;

DO $$
DECLARE
    e RECORD;
    total_cost NUMERIC;
    first_cost NUMERIC;
BEGIN
    FOR e IN
        SELECT 'MERGE' AS kind, t.tenant_id, t.stock_item_id AS lot_id, NULL::uuid AS parent_id,
               t.quantity_delta, t.quantity_after, t.created_at, t.id AS sort_id,
               LAG(t.created_at) OVER (PARTITION BY t.stock_item_id ORDER BY t.created_at, t.id) AS previous_at
        FROM stock_item_tracking t
        WHERE t.tracking_type = 'MERGED'
          AND t.quantity_after > 0
          AND COALESCE(t.notes, '') NOT LIKE 'Merged into stock item %'
        UNION ALL
        SELECT 'CHILD', s.tenant_id, s.id, s.parent_item_id, NULL, NULL, s.created_at, s.id, NULL
        FROM stock_items s
        JOIN stock_items p ON p.id = s.parent_item_id AND p.tenant_id = s.tenant_id
        WHERE s.purchase_price IS NOT DISTINCT FROM p.purchase_price
        ORDER BY 7, 8
    LOOP
        IF e.kind = 'CHILD' THEN
            INSERT INTO merged_cost
            SELECT e.lot_id, m.unit_cost FROM merged_cost m WHERE m.stock_item_id = e.parent_id
            ON CONFLICT DO NOTHING;
            CONTINUE;
        END IF;

        SELECT CASE WHEN m.stock_item_id IS NOT NULL THEN m.unit_cost ELSE s.purchase_price END
        INTO first_cost
        FROM stock_items s LEFT JOIN merged_cost m ON m.stock_item_id = s.id
        WHERE s.id = e.lot_id;

        SELECT CASE WHEN COUNT(*) = COUNT(d.unit_cost) THEN SUM(d.units * d.unit_cost) END
        INTO total_cost
        FROM (
            SELECT -t.quantity_delta AS units,
                   CASE WHEN m.stock_item_id IS NOT NULL THEN m.unit_cost ELSE s.purchase_price END AS unit_cost
            FROM stock_item_tracking t
            JOIN stock_items s ON s.id = t.stock_item_id
            LEFT JOIN merged_cost m ON m.stock_item_id = s.id
            WHERE t.tenant_id = e.tenant_id
              AND t.tracking_type = 'MERGED'
              AND t.notes = 'Merged into stock item ' || e.lot_id
              AND t.quantity_delta < 0
              AND t.created_at <= e.created_at
              AND (e.previous_at IS NULL OR t.created_at > e.previous_at)
        ) d;

        INSERT INTO merged_cost
        VALUES (e.lot_id, ((e.quantity_after - e.quantity_delta) * first_cost + total_cost) / e.quantity_after)
        ON CONFLICT (stock_item_id) DO UPDATE SET unit_cost = EXCLUDED.unit_cost;
    END LOOP;
END $$;

-- A lot without any cost already appears in the list of lots without a cost.
INSERT INTO data_review_items (id, tenant_id, review_type, entity_id, suggested_price)
SELECT gen_random_uuid(), s.tenant_id, 'LOT_MERGED_COST', s.id, ROUND(m.unit_cost, 6)
FROM merged_cost m
JOIN stock_items s ON s.id = m.stock_item_id
WHERE s.quantity > 0
  AND s.customer_id IS NULL
  AND s.purchase_price IS NOT NULL
  AND (m.unit_cost IS NULL OR ROUND(m.unit_cost, 6) <> s.purchase_price)
  AND NOT EXISTS (SELECT 1 FROM audit_event a
                  WHERE a.tenant_id = s.tenant_id AND a.entity_id = s.id AND a.category = 'STOCK_VALUE');
