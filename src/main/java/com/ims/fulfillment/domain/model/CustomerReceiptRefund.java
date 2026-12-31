package com.ims.fulfillment.domain.model;

import com.ims.common.BaseFinancialTransaction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** Unused customer credit paid back in money. */
@Entity
@Table(name = "customer_receipt_refunds")
public class CustomerReceiptRefund extends BaseFinancialTransaction {

    @Column(name = "receipt_id", nullable = false, updatable = false)
    private UUID receiptId;

    @Column(name = "refunded_at", nullable = false, updatable = false)
    private Instant refundedAt;

    protected CustomerReceiptRefund() {
    }

    public CustomerReceiptRefund(UUID receiptId, Instant refundedAt) {
        this.receiptId = receiptId;
        this.refundedAt = refundedAt;
    }

    public UUID getReceiptId() { return receiptId; }
    public Instant getRefundedAt() { return refundedAt; }
}
