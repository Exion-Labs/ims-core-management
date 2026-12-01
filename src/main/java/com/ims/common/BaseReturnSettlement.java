package com.ims.common;

import jakarta.persistence.Column;
import jakarta.persistence.MappedSuperclass;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Shared mapped superclass for customer (RMA) and supplier (RTV) financial settlements.
 */
@MappedSuperclass
public abstract class BaseReturnSettlement extends BaseFinancialTransaction {

    @Column(name = "settlement_type", nullable = false, length = 32)
    private String settlementType;

    @Column(name = "settled_at", nullable = false)
    private Instant settledAt = Instant.now();

    @Column(name = "remaining_credit_amount", precision = 19, scale = 4)
    private BigDecimal remainingCreditAmount;

    protected BaseReturnSettlement() {
    }

    protected BaseReturnSettlement(String defaultPaymentMethod) {
        super(defaultPaymentMethod);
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
        setAmount(amount);
        setCurrency(currency);
        setPaymentMethod(paymentMethod);
        setReference(reference);
        this.settledAt = Instant.now();
        this.remainingCreditAmount = remainingCreditAmount;
        setNotes(notes);
    }

    public String getSettlementType() {
        return settlementType;
    }

    public void setSettlementType(String settlementType) {
        this.settlementType = settlementType;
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
}
