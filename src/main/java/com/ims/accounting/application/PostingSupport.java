package com.ims.accounting.application;

import com.ims.accounting.domain.model.AccountRole;
import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static com.ims.accounting.domain.model.AccountRole.OPENING_EQUITY;

/** Parts shared by the posting rules for sales and purchases. */
@Component
class PostingSupport {

    private final JournalPostingService journals;
    private final JournalLineRepository lineRepository;
    private final MoneyAccountRepository moneyAccountRepository;

    PostingSupport(JournalPostingService journals, JournalLineRepository lineRepository, MoneyAccountRepository moneyAccountRepository) {
        this.journals = journals;
        this.lineRepository = lineRepository;
        this.moneyAccountRepository = moneyAccountRepository;
    }

    /**
     * Changes the balance of an order, which is held in one of two accounts: above zero it is something the business
     * is owed, and below zero it is something the business owes. The change is split by the balance before and after
     * it, so the sequence of deliveries, payments, and voids does not matter.
     */
    void changeOrderBalance(JournalDraft draft, AccountRole owedToUs, AccountRole owedByUs, UUID partnerId, UUID orderId, BigDecimal change) {
        BigDecimal before = lineRepository.netDebit(orderId, List.of(owedToUs, owedByUs));
        BigDecimal after = before.add(change);
        draft.add(owedToUs, after.max(BigDecimal.ZERO).subtract(before.max(BigDecimal.ZERO)), partnerId, orderId);
        draft.add(owedByUs, after.min(BigDecimal.ZERO).subtract(before.min(BigDecimal.ZERO)), partnerId, orderId);
    }

    /**
     * The money line of a payment, or of its void. A void uses the account that the money went back through, when one
     * was chosen. Otherwise the payment was entered by mistake: the void corrects the account of the payment, or opening
     * equity when the payment is from before the start date, because the opening cash was counted separately.
     */
    void moneySide(JournalDraft draft, UUID moneyAccountId, UUID returnedThrough, BigDecimal amount, UUID partnerId, UUID orderId) {
        if (returnedThrough == null && correctsOpening(draft)) {
            draft.add(OPENING_EQUITY, amount, partnerId, orderId);
            return;
        }
        draft.addMoney(ledgerAccountOf(returnedThrough != null ? returnedThrough : moneyAccountId), amount, partnerId, orderId,
                CashFlowCategory.OPERATING);
    }

    /** True for the void of an event from before the start date, which has no journal. */
    boolean correctsOpening(JournalDraft draft) {
        return draft.reversesEventKey != null && !journals.isPosted(draft.reversesEventKey);
    }

    UUID ledgerAccountOf(UUID moneyAccountId) {
        return moneyAccountRepository.findById(moneyAccountId)
                .orElseThrow(() -> new IllegalStateException("Money account not found: " + moneyAccountId)).getLedgerAccountId();
    }
}
