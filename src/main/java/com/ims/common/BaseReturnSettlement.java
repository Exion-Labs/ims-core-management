package com.ims.common;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Shared mapped superclass for customer (RMA) and supplier (RTV) financial settlements.
 */
@MappedSuperclass
public abstract class BaseReturnSettlement extends BaseTenantEntity {

    @Column(name = "settlement_type", nullable = false, length = 32)
    private String settlementType;

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "USD";

    @Column(name = "payment_method", nullable = false, length = 32)
    private String paymentMethod = "CASH";

    @Column(name = "reference", length = 128)
    private String reference;

    @Column(name = "settled_at", nullable = false)
    private Instant settledAt = Instant.now();

    @Column(name = "remaining_credit_amount", precision = 19, scale = 4)
    private BigDecimal remainingCreditAmount;

    @Column(name = "notes", length = 500)
    private String notes;

    @Column(name = "voided", nullable = false)
    private boolean voided = false;

    @Column(name = "voided_at")
    private Instant voidedAt;

    @Column(name = "void_reason", length = 250)
    private String voidReason;

    @Column(name = "voided_by")
    private UUID voidedBy;

    protected BaseReturnSettlement() {
    }

    protected BaseReturnSettlement(String defaultPaymentMethod) {
        this.paymentMethod = defaultPaymentMethod;
    }

    public void populate(
            String settlementType,
            BigDecimal amount,
            String currency,
            String paymentMethod,
            String reference,
            BigDecimal remainingCreditAmount,
            String notes
    ) {
        this.settlementType = settlementType;
        this.amount = amount;
        this.currency = currency;
        this.paymentMethod = paymentMethod;
        this.reference = reference;
        this.settledAt = Instant.now();
        this.remainingCreditAmount = remainingCreditAmount;
        this.notes = notes;
    }

    public String getSettlementType() {
        return settlementType;
    }

    public void setSettlementType(String settlementType) {
        this.settlementType = settlementType;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public String getCurrency() {
        return currency;
    }

    public void setCurrency(String currency) {
        this.currency = currency;
    }

    public String getPaymentMethod() {
        return paymentMethod;
    }

    public void setPaymentMethod(String paymentMethod) {
        this.paymentMethod = paymentMethod;
    }

    public String getReference() {
        return reference;
    }

    public void setReference(String reference) {
        this.reference = reference;
    }

    public Instant getSettledAt() {
        return settledAt;
    }

    public void setSettledAt(Instant settledAt) {
        this.settledAt = settledAt;
    }

    public BigDecimal getRemainingCreditAmount() {
        return remainingCreditAmount;
    }

    public void setRemainingCreditAmount(BigDecimal remainingCreditAmount) {
        this.remainingCreditAmount = remainingCreditAmount;
    }

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public boolean isVoided() {
        return voided;
    }

    public void setVoided(boolean voided) {
        this.voided = voided;
    }

    public Instant getVoidedAt() {
        return voidedAt;
    }

    public void setVoidedAt(Instant voidedAt) {
        this.voidedAt = voidedAt;
    }

    public String getVoidReason() {
        return voidReason;
    }

    public void setVoidReason(String voidReason) {
        this.voidReason = voidReason;
    }

    public UUID getVoidedBy() {
        return voidedBy;
    }

    public void setVoidedBy(UUID voidedBy) {
        this.voidedBy = voidedBy;
    }
}
