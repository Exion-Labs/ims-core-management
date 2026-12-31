package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.CashFlowCategory;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A journal prepared by a posting rule. The event key identifies the business event and can be posted only once. */
public final class JournalDraft {

    /** Exactly one of role and accountId is set. */
    record Line(AccountRole role, UUID accountId, BigDecimal debit, BigDecimal credit,
                UUID partnerId, UUID orderId, CashFlowCategory cashFlowCategory) {
    }

    final LocalDate date;
    final String eventType;
    final String sourceType;
    final UUID sourceId;
    final String eventKey;
    final String description;
    final List<Line> lines = new ArrayList<>();

    public JournalDraft(LocalDate date, String eventType, String sourceType, UUID sourceId, String eventKey, String description) {
        this.date = date;
        this.eventType = eventType;
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.eventKey = eventKey;
        this.description = description;
    }

    public JournalDraft debit(AccountRole role, BigDecimal amount, UUID partnerId, UUID orderId) {
        lines.add(new Line(role, null, amount, BigDecimal.ZERO, partnerId, orderId, null));
        return this;
    }

    public JournalDraft credit(AccountRole role, BigDecimal amount, UUID partnerId, UUID orderId) {
        lines.add(new Line(role, null, BigDecimal.ZERO, amount, partnerId, orderId, null));
        return this;
    }

    /** Money received into a cash, bank, or clearing account. */
    public JournalDraft moneyIn(UUID accountId, BigDecimal amount, UUID partnerId, UUID orderId, CashFlowCategory category) {
        lines.add(new Line(null, accountId, amount, BigDecimal.ZERO, partnerId, orderId, category));
        return this;
    }

    /** Money paid from a cash, bank, or clearing account. */
    public JournalDraft moneyOut(UUID accountId, BigDecimal amount, UUID partnerId, UUID orderId, CashFlowCategory category) {
        lines.add(new Line(null, accountId, BigDecimal.ZERO, amount, partnerId, orderId, category));
        return this;
    }
}
