-- Details that each shop prints on its bills.
ALTER TABLE tenants ADD COLUMN address VARCHAR(500);
ALTER TABLE tenants ADD COLUMN phone VARCHAR(80);
ALTER TABLE tenants ADD COLUMN bill_terms VARCHAR(2000);
ALTER TABLE tenants ADD COLUMN bill_style VARCHAR(32) NOT NULL DEFAULT 'STANDARD';

-- The user who created the order. Earlier orders have no name, and their bills leave the line out.
ALTER TABLE sales_orders ADD COLUMN salesperson_name VARCHAR(200);
