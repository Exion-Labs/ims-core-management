package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.domain.model.LedgerEvent;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A journal prepared by a posting rule. The event key identifies the business event and can be posted only once. */
public final class JournalDraft {

    /** Exactly one of role and accountId is set. */
    record Line(AccountRole role, UUID accountId, BigDecimal debit, BigDecimal credit,
                UUID partnerId, UUID orderId, UUID partId, CashFlowCategory cashFlowCategory) {
    }

    final LocalDate date;
    final LedgerEvent eventType;
    final String sourceType;
    final UUID sourceId;
    final String eventKey;
    final String description;
    final List<Line> lines = new ArrayList<>();
    String reversesEventKey;

    public JournalDraft(LocalDate date, LedgerEvent eventType, String sourceType, UUID sourceId, String eventKey, String description) {
        this.date = date;
        this.eventType = eventType;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.eventKey = eventKey;
        this.description = description;
    }

    /** Links this journal to the one it reverses, when that event was posted. */
    public JournalDraft reverses(String originalEventKey) {
        this.reversesEventKey = originalEventKey;
        return this;
    }

    /** Adds a debit when the amount is positive and a credit when it is negative. */
    public JournalDraft add(AccountRole role, BigDecimal amount, UUID partnerId, UUID orderId) {
        return addPart(role, amount, partnerId, orderId, null);
    }

    /** The same for sales, sales returns, and cost of goods sold of one item. */
    public JournalDraft addPart(AccountRole role, BigDecimal amount, UUID partnerId, UUID orderId, UUID partId) {
        lines.add(new Line(role, null, amount.max(BigDecimal.ZERO), amount.min(BigDecimal.ZERO).negate(), partnerId, orderId, partId, null));
        return this;
    }

    /** The same for an account that no posting rule refers to by role, such as an expense category. */
    public JournalDraft addAccount(UUID accountId, BigDecimal amount) {
        return addMoney(accountId, amount, null, null, null);
    }

    /** Adds money received when the amount is positive and money paid when it is negative. */
    public JournalDraft addMoney(UUID accountId, BigDecimal amount, UUID partnerId, UUID orderId, CashFlowCategory category) {
        lines.add(new Line(null, accountId, amount.max(BigDecimal.ZERO), amount.min(BigDecimal.ZERO).negate(), partnerId, orderId, null, category));
        return this;
    }
}
