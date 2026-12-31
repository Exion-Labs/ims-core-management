package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

@Entity
@Table(name = "gl_accounts")
public class LedgerAccount extends VersionedTenantEntity {

    @Column(nullable = false, length = 20)
    private String code;

    @Column(nullable = false, length = 150)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, updatable = false, length = 16)
    private AccountType type;

    /** Null for accounts that no posting rule refers to by role, such as cash and bank accounts. */
    @Enumerated(EnumType.STRING)
    @Column(updatable = false, length = 40)
    private AccountRole role;

    @Column(nullable = false)
    private boolean active = true;

    protected LedgerAccount() {
    }

    public LedgerAccount(AccountRole role) {
        this(role.code(), role.accountName(), role.type());
        this.role = role;
    }

    public LedgerAccount(String code, String name, AccountType type) {
        this.code = code;
        this.name = name;
        this.type = type;
    }

    public void rename(String name) {
        this.name = name;
    }

    public String getCode() { return code; }
    public String getName() { return name; }
    public AccountType getType() { return type; }
    public AccountRole getRole() { return role; }
    public boolean isActive() { return active; }
}
