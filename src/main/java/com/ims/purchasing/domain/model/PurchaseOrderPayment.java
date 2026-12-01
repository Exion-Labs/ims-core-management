package com.ims.purchasing.domain.model;

import com.ims.common.BaseFinancialTransaction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "purchase_order_payments")
public class PurchaseOrderPayment extends BaseFinancialTransaction {

    @Column(name = "purchase_order_id", nullable = false)
    private UUID purchaseOrderId;

    @Column(name = "source_rtv_settlement_id")
    private UUID sourceRtvSettlementId;

    @Column(name = "paid_at", nullable = false)
    private Instant paidAt = Instant.now();

    public PurchaseOrderPayment() {
        super("BANK_TRANSFER");
    }

    public UUID getPurchaseOrderId() { return purchaseOrderId; }
    public void setPurchaseOrderId(UUID purchaseOrderId) { this.purchaseOrderId = purchaseOrderId; }
    public UUID getSourceRtvSettlementId() { return sourceRtvSettlementId; }
    public void setSourceRtvSettlementId(UUID sourceRtvSettlementId) { this.sourceRtvSettlementId = sourceRtvSettlementId; }
    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }
}
