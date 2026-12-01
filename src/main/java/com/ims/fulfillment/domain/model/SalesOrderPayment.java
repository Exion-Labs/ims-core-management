package com.ims.fulfillment.domain.model;

import com.ims.common.BaseFinancialTransaction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "sales_order_payments")
public class SalesOrderPayment extends BaseFinancialTransaction {

    @Column(name = "sales_order_id", nullable = false)
    private UUID salesOrderId;

    @Column(name = "customer_receipt_id")
    private UUID customerReceiptId;

    @Column(name = "source_rma_settlement_id")
    private UUID sourceRmaSettlementId;

    @Column(name = "paid_at", nullable = false)
    private Instant paidAt = Instant.now();

    public SalesOrderPayment() {
        super("CASH");
    }

    public UUID getSalesOrderId() { return salesOrderId; }
    public void setSalesOrderId(UUID salesOrderId) { this.salesOrderId = salesOrderId; }
    public UUID getCustomerReceiptId() { return customerReceiptId; }
    public void setCustomerReceiptId(UUID customerReceiptId) { this.customerReceiptId = customerReceiptId; }
    public UUID getSourceRmaSettlementId() { return sourceRmaSettlementId; }
    public void setSourceRmaSettlementId(UUID sourceRmaSettlementId) { this.sourceRmaSettlementId = sourceRmaSettlementId; }
    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }
}
