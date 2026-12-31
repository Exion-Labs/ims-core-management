-- The credit of an exchange is applied to its replacement sales order. The settlement on the return and the
-- payment on the order are saved as a pair.
ALTER TABLE return_order_settlements
    DROP CONSTRAINT chk_ros_type,
    ADD CONSTRAINT chk_ros_type CHECK (settlement_type IN
        ('CUSTOMER_REFUND', 'CUSTOMER_PAYMENT', 'STORE_CREDIT', 'INVOICE_BALANCE_OFFSET', 'REPLACEMENT_ORDER_CREDIT'));

CREATE INDEX idx_ro_replacement_order ON return_orders(tenant_id, replacement_sales_order_id)
    WHERE replacement_sales_order_id IS NOT NULL;
