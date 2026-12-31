package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.util.UUID;

/** Each category has its own ledger account. Equipment uses an asset account; the others use expense accounts. */
@Entity
@Table(name = "expense_categories")
public class ExpenseCategory extends VersionedTenantEntity {

    @Column(nullable = false, length = 150)
    private String name;

    @Column(name = "gl_account_id", nullable = false, updatable = false)
    private UUID ledgerAccountId;

    @Column(nullable = false)
    private boolean active = true;

    protected ExpenseCategory() {
    }

    public ExpenseCategory(String name, UUID ledgerAccountId) {
        this.name = name;
        this.ledgerAccountId = ledgerAccountId;
    }

    public String getName() { return name; }
    public UUID getLedgerAccountId() { return ledgerAccountId; }
    public boolean isActive() { return active; }

    public void update(String name, boolean active) {
        this.name = name;
        this.active = active;
    }
}
