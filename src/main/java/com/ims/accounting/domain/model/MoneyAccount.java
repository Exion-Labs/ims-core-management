package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "money_accounts")
public class MoneyAccount extends VersionedTenantEntity {

    public enum Kind {
        CASH,
        BANK,
        CLEARING
    }

    @Column(nullable = false, length = 150)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private Kind kind;

    @Column(name = "gl_account_id", nullable = false, updatable = false)
    private UUID ledgerAccountId;

    @Column(nullable = false)
    private boolean active = true;

    /** Entered during setup. Null when the user has not entered it, and on accounts added after the books started. */
    @Column(name = "opening_balance", precision = 19, scale = 2)
    private BigDecimal openingBalance;

    protected MoneyAccount() {
    }

    public MoneyAccount(String name, Kind kind, UUID ledgerAccountId) {
        this.name = name;
        this.kind = kind;
        this.ledgerAccountId = ledgerAccountId;
    }

    public void update(String name, boolean active) {
        this.name = name;
        this.active = active;
    }

    public void setOpeningBalance(BigDecimal openingBalance) {
        this.openingBalance = openingBalance;
    }

    public BigDecimal getOpeningBalance() { return openingBalance; }
    public String getName() { return name; }
    public Kind getKind() { return kind; }
    public UUID getLedgerAccountId() { return ledgerAccountId; }
    public boolean isActive() { return active; }
}
