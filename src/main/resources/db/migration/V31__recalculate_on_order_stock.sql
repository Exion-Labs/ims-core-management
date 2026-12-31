-- On-order stock is the unreceived quantity of PLACED and IN_PROGRESS purchase orders.
-- Holding, editing, or cancelling an order on hold previously left the counter wrong, so it is recalculated.
UPDATE part_stock_summaries s
SET on_order = COALESCE((
    SELECT SUM(GREATEST(l.quantity - l.received, 0) * l.pack_quantity)
    FROM purchase_order_line_items l
    JOIN purchase_orders o ON o.tenant_id = l.tenant_id AND o.id = l.purchase_order_id
    WHERE l.tenant_id = s.tenant_id
      AND l.part_id = s.part_id
      AND o.status IN ('PLACED', 'IN_PROGRESS')
), 0);
