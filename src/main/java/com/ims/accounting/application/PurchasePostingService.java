package com.ims.accounting.application;

import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.spi.PurchasePostingPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static com.ims.accounting.domain.model.AccountRole.ACCOUNTS_PAYABLE;
import static com.ims.accounting.domain.model.AccountRole.INVENTORY;
import static com.ims.accounting.domain.model.AccountRole.PURCHASE_COSTS;
import static com.ims.accounting.domain.model.AccountRole.SUPPLIER_ADVANCES;
import static com.ims.accounting.domain.model.AccountRole.SUPPLIER_CREDIT;

/** Posting rules for purchases. In a draft, a positive amount is a debit and a negative amount is a credit. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class PurchasePostingService implements PurchasePostingPort {

    private static final String ORDER = "PURCHASE_ORDER";
    private static final String PAYMENT = "PURCHASE_ORDER_PAYMENT";
    private static final String RETURN = "PURCHASE_RETURN_ORDER";

    private final JournalPostingService journals;
    private final PostingSupport support;

    public PurchasePostingService(JournalPostingService journals, PostingSupport support) {
        this.journals = journals;
        this.support = support;
    }

    @Override
    public void goodsReceived(Order order, LocalDate date, BigDecimal stockValue, BigDecimal extraCosts) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.GOODS_RECEIVED, ORDER, order.id(),
                journals.nextKey("receipt-of-goods:" + order.id()), "Goods received on " + order.reference());
        draft.add(INVENTORY, stockValue, null, order.id());
        draft.add(PURCHASE_COSTS, extraCosts, order.supplierId(), order.id());
        changeOrderBalance(draft, order, stockValue.add(extraCosts).negate());
        journals.post(draft);
    }

    @Override
    public void extraCostAdded(Order order, UUID extraLineId, LocalDate date, BigDecimal amount) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.PURCHASE_EXTRA_COST, ORDER, order.id(),
                "purchase-extra:" + extraLineId, "Extra cost on " + order.reference());
        draft.add(PURCHASE_COSTS, amount, order.supplierId(), order.id());
        changeOrderBalance(draft, order, amount.negate());
        journals.post(draft);
    }

    @Override
    public void orderRounded(Order order, LocalDate date, BigDecimal difference) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.ORDER_ROUNDING, ORDER, order.id(),
                journals.nextKey("order-rounding:" + order.id()), "Rounding difference on " + order.reference());
        draft.add(PURCHASE_COSTS, difference, order.supplierId(), order.id());
        changeOrderBalance(draft, order, difference.negate());
        journals.post(draft);
    }

    @Override
    public void paymentRecorded(Order order, Payment payment, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date,
                payment.withSupplierCredit() ? LedgerEvent.SUPPLIER_CREDIT_APPLIED : LedgerEvent.SUPPLIER_PAYMENT,
                PAYMENT, payment.id(), paymentKey(payment.id()), "Payment on " + order.reference());
        fundingSide(draft, order, payment, null, payment.amount().negate());
        changeOrderBalance(draft, order, payment.amount());
        journals.post(draft);
    }

    @Override
    public void paymentVoided(Order order, Payment payment, UUID returnedThrough, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SUPPLIER_PAYMENT_VOIDED, PAYMENT, payment.id(),
                "supplier-payment-void:" + payment.id(), "Payment voided on " + order.reference()).reverses(paymentKey(payment.id()));
        fundingSide(draft, order, payment, returnedThrough, payment.amount());
        changeOrderBalance(draft, order, payment.amount().negate());
        journals.post(draft);
    }

    @Override
    public void returnSent(Return returnOrder, LocalDate date, BigDecimal debit, BigDecimal cost) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SUPPLIER_RETURN_SENT, RETURN, returnOrder.id(),
                "supplier-return:" + returnOrder.id(), "Goods returned on " + returnOrder.reference());
        draft.add(SUPPLIER_CREDIT, debit, returnOrder.supplierId(), null);
        draft.add(INVENTORY, cost.negate(), null, null);
        draft.add(PURCHASE_COSTS, cost.subtract(debit), returnOrder.supplierId(), null);
        journals.post(draft);
    }

    @Override
    public void replacementReceived(Return returnOrder, LocalDate date, BigDecimal value) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SUPPLIER_REPLACEMENT_RECEIVED, RETURN, returnOrder.id(),
                journals.nextKey("supplier-replacement:" + returnOrder.id()), "Replacement received on " + returnOrder.reference());
        draft.add(INVENTORY, value, null, null);
        draft.add(SUPPLIER_CREDIT, value.negate(), returnOrder.supplierId(), null);
        journals.post(draft);
    }

    @Override
    public void refundReceived(Return returnOrder, UUID settlementId, BigDecimal amount, UUID moneyAccountId, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SUPPLIER_RETURN_SETTLED, RETURN, returnOrder.id(),
                refundKey(settlementId), "Refund on " + returnOrder.reference());
        support.moneySide(draft, moneyAccountId, null, amount, returnOrder.supplierId(), null);
        draft.add(SUPPLIER_CREDIT, amount.negate(), returnOrder.supplierId(), null);
        journals.post(draft);
    }

    @Override
    public void refundVoided(Return returnOrder, UUID settlementId, BigDecimal amount, UUID moneyAccountId, UUID returnedThrough,
                             LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SUPPLIER_RETURN_SETTLEMENT_VOIDED, RETURN, returnOrder.id(),
                "supplier-refund-void:" + settlementId, "Refund on " + returnOrder.reference() + " voided").reverses(refundKey(settlementId));
        support.moneySide(draft, moneyAccountId, returnedThrough, amount.negate(), returnOrder.supplierId(), null);
        draft.add(SUPPLIER_CREDIT, amount, returnOrder.supplierId(), null);
        journals.post(draft);
    }

    private void fundingSide(JournalDraft draft, Order order, Payment payment, UUID returnedThrough, BigDecimal amount) {
        if (payment.withSupplierCredit()) {
            draft.add(SUPPLIER_CREDIT, amount, order.supplierId(), null);
        } else {
            support.moneySide(draft, payment.moneyAccountId(), returnedThrough, amount, order.supplierId(), order.id());
        }
    }

    private void changeOrderBalance(JournalDraft draft, Order order, BigDecimal change) {
        support.changeOrderBalance(draft, SUPPLIER_ADVANCES, ACCOUNTS_PAYABLE, order.supplierId(), order.id(), change);
    }

    private static String paymentKey(UUID id) {
        return "supplier-payment:" + id;
    }

    private static String refundKey(UUID id) {
        return "supplier-refund:" + id;
    }
}
