package com.ims.accounting.domain.model;

import com.ims.common.VersionedTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.util.UUID;

/** The account that payment forms select first for a payment method. */
@Entity
@Table(name = "money_account_defaults")
public class MoneyAccountDefault extends VersionedTenantEntity {

    @Column(name = "payment_method", nullable = false, updatable = false, length = 32)
    private String paymentMethod;

    @Column(name = "money_account_id", nullable = false)
    private UUID moneyAccountId;

    protected MoneyAccountDefault() {
    }

    public MoneyAccountDefault(String paymentMethod, UUID moneyAccountId) {
        this.paymentMethod = paymentMethod;
        this.moneyAccountId = moneyAccountId;
    }

    public String getPaymentMethod() { return paymentMethod; }
    public UUID getMoneyAccountId() { return moneyAccountId; }
}
