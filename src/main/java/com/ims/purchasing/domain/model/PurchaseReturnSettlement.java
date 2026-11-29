package com.ims.purchasing.domain.model;

import com.ims.common.BaseReturnSettlement;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "purchase_return_settlements")
public class PurchaseReturnSettlement extends BaseReturnSettlement {

    @Column(name = "purchase_return_order_id", nullable = false)
    private UUID purchaseReturnOrderId;

    public PurchaseReturnSettlement() {
        super("BANK_TRANSFER");
    }

    public UUID getPurchaseReturnOrderId() {
        return purchaseReturnOrderId;
    }

    public void setPurchaseReturnOrderId(UUID purchaseReturnOrderId) {
        this.purchaseReturnOrderId = purchaseReturnOrderId;
    }
}
