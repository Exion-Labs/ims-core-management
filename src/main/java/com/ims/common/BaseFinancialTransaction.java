package com.ims.common;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Shared mapped superclass for tenant-scoped payment and settlement entities
 * carrying monetary amount, payment method, reference, notes, and voiding metadata.
 */
@MappedSuperclass
public abstract class BaseFinancialTransaction extends BaseTenantEntity {

    @Column(name = "amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "LKR";

    @Column(name = "payment_method", nullable = false, length = 32)
    private String paymentMethod = "CASH";

    @Column(name = "reference", length = 128)
    private String reference;

    @Column(name = "notes", length = 500)
    private String notes;

    /** The cash or bank account used. Null when no money moved, and on payments from before the books started. */
    @Column(name = "money_account_id")
    private UUID moneyAccountId;

    @Column(name = "voided", nullable = false)
    private boolean voided = false;

    @Column(name = "voided_at")
    private Instant voidedAt;

    @Column(name = "void_reason", length = 250)
    private String voidReason;

    @Column(name = "voided_by")
    private UUID voidedBy;

    protected BaseFinancialTransaction() {
    }

    protected BaseFinancialTransaction(String defaultPaymentMethod) {
        this.paymentMethod = defaultPaymentMethod;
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

    public String getNotes() {
        return notes;
    }

    public void setNotes(String notes) {
        this.notes = notes;
    }

    public UUID getMoneyAccountId() {
        return moneyAccountId;
    }

    public void setMoneyAccountId(UUID moneyAccountId) {
        this.moneyAccountId = moneyAccountId;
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
