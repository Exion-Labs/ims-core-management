package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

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

    protected MoneyAccount() {
    }

    public MoneyAccount(String name, Kind kind, UUID ledgerAccountId) {
        this.name = name;
        this.kind = kind;
        this.ledgerAccountId = ledgerAccountId;
    }

    public String getName() { return name; }
    public Kind getKind() { return kind; }
    public UUID getLedgerAccountId() { return ledgerAccountId; }
    public boolean isActive() { return active; }
}
