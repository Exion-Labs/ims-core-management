package com.ims.accounting.domain.model;

import com.ims.common.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Immutable
@Table(name = "gl_journal_lines")
public class JournalLine extends BaseTenantEntity {

    @Column(name = "journal_id", nullable = false)
    private UUID journalId;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal debit;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal credit;

    @Column(name = "partner_id")
    private UUID partnerId;

    @Column(name = "order_id")
    private UUID orderId;

    /** The item sold. Set on lines for sales, sales returns, and cost of goods sold when they concern one item. */
    @Column(name = "part_id")
    private UUID partId;

    @Enumerated(EnumType.STRING)
    @Column(name = "cash_flow_category", length = 16)
    private CashFlowCategory cashFlowCategory;

    protected JournalLine() {
    }

    public JournalLine(UUID journalId, UUID accountId, BigDecimal debit, BigDecimal credit,
                       UUID partnerId, UUID orderId, UUID partId, CashFlowCategory cashFlowCategory) {
        this.journalId = journalId;
        this.accountId = accountId;
        this.debit = debit;
        this.credit = credit;
        this.partnerId = partnerId;
        this.orderId = orderId;
        this.partId = partId;
        this.cashFlowCategory = cashFlowCategory;
    }

    public JournalLine reversedFor(UUID reversalId) {
        return new JournalLine(reversalId, accountId, credit, debit, partnerId, orderId, partId, cashFlowCategory);
    }

    public UUID getJournalId() { return journalId; }
    public UUID getAccountId() { return accountId; }
    public BigDecimal getDebit() { return debit; }
    public BigDecimal getCredit() { return credit; }
    public UUID getPartnerId() { return partnerId; }
    public UUID getOrderId() { return orderId; }
    public UUID getPartId() { return partId; }
    public CashFlowCategory getCashFlowCategory() { return cashFlowCategory; }
}
