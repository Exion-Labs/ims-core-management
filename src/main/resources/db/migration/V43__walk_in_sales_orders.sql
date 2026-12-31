-- The person on a walk-in order. customer_id still refers to the shared walk-in record of the tenant.
ALTER TABLE sales_orders ADD COLUMN guest_name VARCHAR(150);
ALTER TABLE sales_orders ADD COLUMN guest_phone VARCHAR(40);

-- Bills made from a walk-in appointment take the guest from the appointment.
UPDATE sales_orders so
SET guest_name = a.guest_name, guest_phone = a.guest_phone
FROM companies c, appointments a
WHERE c.tenant_id = so.tenant_id AND c.id = so.customer_id AND c.walk_in
  AND a.tenant_id = so.tenant_id AND a.sales_order_id = so.id AND a.guest_name IS NOT NULL;

-- Every other order on the shared record follows the same rules, so it needs a name as well.
UPDATE sales_orders so
SET guest_name = 'Walk-in guest'
FROM companies c
WHERE c.tenant_id = so.tenant_id AND c.id = so.customer_id AND c.walk_in AND so.guest_name IS NULL;
