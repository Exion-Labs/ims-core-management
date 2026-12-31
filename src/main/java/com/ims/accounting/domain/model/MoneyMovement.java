package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Money that moves without an order, return, or expense. */
@Entity
@Table(name = "money_movements")
public class MoneyMovement extends VersionedTenantEntity {

    public enum Type {
        TRANSFER,
        /** A customer check reached the bank. */
        CHECK_CLEARED,
        OWNER_IN,
        OWNER_OUT,
        LOAN_RECEIVED,
        LOAN_REPAID,
        /** Income that does not come from sales, such as bank interest. */
        OTHER_INCOME
    }

    @Enumerated(EnumType.STRING)
    @Column(name = "movement_type", nullable = false, updatable = false, length = 24)
    private Type type;

    @Column(name = "movement_date", nullable = false, updatable = false)
    private LocalDate date;

    /** For a loan repayment, the part that reduces the loan. */
    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "interest_amount", nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal interestAmount;

    /** The account that pays or receives. For a transfer, the account that pays. */
    @Column(name = "money_account_id", nullable = false, updatable = false)
    private UUID moneyAccountId;

    @Column(name = "to_account_id", updatable = false)
    private UUID toAccountId;

    @Column(updatable = false, length = 500)
    private String description;

    @Column(nullable = false)
    private boolean voided;

    @Column(name = "voided_at")
    private Instant voidedAt;

    @Column(name = "void_reason", length = 250)
    private String voidReason;

    protected MoneyMovement() {
    }

    public MoneyMovement(Type type, LocalDate date, BigDecimal amount, BigDecimal interestAmount,
                         UUID moneyAccountId, UUID toAccountId, String description) {
        this.type = type;
        this.date = date;
        this.amount = amount;
        this.interestAmount = interestAmount;
        this.moneyAccountId = moneyAccountId;
        this.toAccountId = toAccountId;
        this.description = description;
    }

    public Type getType() { return type; }
    public LocalDate getDate() { return date; }
    public BigDecimal getAmount() { return amount; }
    public BigDecimal getInterestAmount() { return interestAmount; }
    public UUID getMoneyAccountId() { return moneyAccountId; }
    public UUID getToAccountId() { return toAccountId; }
    public String getDescription() { return description; }
    public boolean isVoided() { return voided; }
    public Instant getVoidedAt() { return voidedAt; }
    public String getVoidReason() { return voidReason; }

    public void markVoided(String reason) {
        this.voided = true;
        this.voidedAt = Instant.now();
        this.voidReason = reason;
    }
}
