package com.ims.purchasing.domain.model;

import com.ims.common.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "purchase_return_settlements")
public class PurchaseReturnSettlement extends BaseTenantEntity {

    @Column(name = "purchase_return_order_id", nullable = false)
    private UUID purchaseReturnOrderId;

    @Column(name = "settlement_type", nullable = false, length = 32)
    private String settlementType;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "USD";

    @Column(name = "payment_method", nullable = false, length = 32)
    private String paymentMethod = "BANK_TRANSFER";

    @Column(name = "reference", length = 128)
    private String reference;

    @Column(name = "settled_at", nullable = false)
    private Instant settledAt = Instant.now();

    @Column(name = "remaining_credit_amount", precision = 19, scale = 4)
    private BigDecimal remainingCreditAmount;

    @Column(name = "notes", length = 500)
    private String notes;

    public UUID getPurchaseReturnOrderId() { return purchaseReturnOrderId; }
    public void setPurchaseReturnOrderId(UUID purchaseReturnOrderId) { this.purchaseReturnOrderId = purchaseReturnOrderId; }
    public String getSettlementType() { return settlementType; }
    public void setSettlementType(String settlementType) { this.settlementType = settlementType; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getPaymentMethod() { return paymentMethod; }
    public void setPaymentMethod(String paymentMethod) { this.paymentMethod = paymentMethod; }
    public String getReference() { return reference; }
    public void setReference(String reference) { this.reference = reference; }
    public Instant getSettledAt() { return settledAt; }
    public void setSettledAt(Instant settledAt) { this.settledAt = settledAt; }
    public BigDecimal getRemainingCreditAmount() { return remainingCreditAmount; }
    public void setRemainingCreditAmount(BigDecimal remainingCreditAmount) { this.remainingCreditAmount = remainingCreditAmount; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
}
