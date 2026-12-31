package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A cost, or equipment bought, that is paid at once or later. */
@Entity
@Table(name = "expenses")
public class Expense extends VersionedTenantEntity {

    @Column(name = "category_id", nullable = false, updatable = false)
    private UUID categoryId;

    @Column(name = "expense_date", nullable = false, updatable = false)
    private LocalDate expenseDate;

    @Column(nullable = false, updatable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(updatable = false, length = 150)
    private String payee;

    @Column(updatable = false, length = 500)
    private String description;

    /** Owed before the books started, so it belongs to the opening balances. */
    @Column(nullable = false, updatable = false)
    private boolean opening;

    /** Null while unpaid. */
    @Column(name = "money_account_id")
    private UUID moneyAccountId;

    @Column(name = "paid_on")
    private LocalDate paidOn;

    @Column(nullable = false)
    private boolean voided;

    @Column(name = "voided_at")
    private Instant voidedAt;

    @Column(name = "void_reason", length = 250)
    private String voidReason;

    protected Expense() {
    }

    public Expense(UUID categoryId, LocalDate expenseDate, BigDecimal amount, String payee, String description, boolean opening) {
        this.categoryId = categoryId;
        this.expenseDate = expenseDate;
        this.amount = amount;
        this.payee = payee;
        this.description = description;
        this.opening = opening;
    }

    public void markPaid(UUID moneyAccountId, LocalDate paidOn) {
        this.moneyAccountId = moneyAccountId;
        this.paidOn = paidOn;
    }

    public UUID getCategoryId() { return categoryId; }
    public LocalDate getExpenseDate() { return expenseDate; }
    public BigDecimal getAmount() { return amount; }
    public String getPayee() { return payee; }
    public String getDescription() { return description; }
    public boolean isOpening() { return opening; }
    public UUID getMoneyAccountId() { return moneyAccountId; }
    public LocalDate getPaidOn() { return paidOn; }
    public boolean isPaid() { return paidOn != null; }
    public boolean isVoided() { return voided; }
    public Instant getVoidedAt() { return voidedAt; }
    public String getVoidReason() { return voidReason; }

    public void markVoided(String reason) {
        this.voided = true;
        this.voidedAt = Instant.now();
        this.voidReason = reason;
    }
}
