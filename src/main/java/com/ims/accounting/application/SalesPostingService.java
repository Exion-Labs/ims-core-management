package com.ims.accounting.application;

import com.ims.accounting.domain.model.CashFlowCategory;
import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
import com.ims.accounting.infrastructure.persistence.MoneyAccountRepository;
import com.ims.accounting.spi.SalesPostingPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.ims.accounting.domain.model.AccountRole.ACCOUNTS_RECEIVABLE;
import static com.ims.accounting.domain.model.AccountRole.COST_OF_GOODS_SOLD;
import static com.ims.accounting.domain.model.AccountRole.CUSTOMER_ADVANCES;
import static com.ims.accounting.domain.model.AccountRole.CUSTOMER_CREDIT;
import static com.ims.accounting.domain.model.AccountRole.INVENTORY;
import static com.ims.accounting.domain.model.AccountRole.OPENING_EQUITY;
import static com.ims.accounting.domain.model.AccountRole.OTHER_INCOME;
import static com.ims.accounting.domain.model.AccountRole.SALES;
import static com.ims.accounting.domain.model.AccountRole.SALES_RETURNS;

/** Posting rules for sales. In a draft, a positive amount is a debit and a negative amount is a credit. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class SalesPostingService implements SalesPostingPort {

    private static final String ORDER = "SALES_ORDER";
    private static final String PAYMENT = "SALES_ORDER_PAYMENT";
    private static final String RECEIPT = "CUSTOMER_RECEIPT";
    private static final String RETURN = "RETURN_ORDER";

    private final JournalPostingService journals;
    private final JournalLineRepository lineRepository;
    private final MoneyAccountRepository moneyAccountRepository;

    public SalesPostingService(JournalPostingService journals, JournalLineRepository lineRepository,
                               MoneyAccountRepository moneyAccountRepository) {
        this.journals = journals;
        this.lineRepository = lineRepository;
        this.moneyAccountRepository = moneyAccountRepository;
    }

    @Override
    public void goodsShipped(Order order, UUID shipmentId, String shipmentReference, LocalDate date,
                             BigDecimal revenue, BigDecimal cost) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.GOODS_SHIPPED, ORDER, order.id(), "shipment:" + shipmentId,
                "Shipment " + shipmentReference + " of " + order.reference());
        changeOrderBalance(draft, order, revenue);
        draft.add(SALES, revenue.negate(), order.customerId(), order.id());
        draft.add(COST_OF_GOODS_SOLD, cost, order.customerId(), order.id());
        draft.add(INVENTORY, cost.negate(), null, order.id());
        journals.post(draft);
    }

    @Override
    public void servicesDelivered(Order order, LocalDate date, BigDecimal revenue) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SERVICES_DELIVERED, ORDER, order.id(),
                journals.nextKey("services:" + order.id()), "Services delivered on " + order.reference());
        changeOrderBalance(draft, order, revenue);
        draft.add(SALES, revenue.negate(), order.customerId(), order.id());
        journals.post(draft);
    }

    /** Services delivered before the start date are part of the opening balances, so they are not taken out of sales. */
    @Override
    public void serviceDeliveryUndone(Order order, LocalDate date, BigDecimal revenue) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        BigDecimal posted = lineRepository.netDebit(order.id(), List.of(SALES), List.of(LedgerEvent.SERVICES_DELIVERED,
                LedgerEvent.SERVICE_DELIVERY_UNDONE, LedgerEvent.ORDER_ROUNDING)).negate();
        BigDecimal fromSales = revenue.min(posted.max(BigDecimal.ZERO));
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SERVICE_DELIVERY_UNDONE, ORDER, order.id(),
                journals.nextKey("services-undone:" + order.id()), "Service delivery undone on " + order.reference());
        changeOrderBalance(draft, order, revenue.negate());
        draft.add(SALES, fromSales, order.customerId(), order.id());
        draft.add(OPENING_EQUITY, revenue.subtract(fromSales), order.customerId(), order.id());
        journals.post(draft);
    }

    @Override
    public void orderRounded(Order order, LocalDate date, BigDecimal difference) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.ORDER_ROUNDING, ORDER, order.id(),
                journals.nextKey("order-rounding:" + order.id()), "Rounding difference on " + order.reference());
        changeOrderBalance(draft, order, difference);
        draft.add(SALES, difference.negate(), order.customerId(), order.id());
        journals.post(draft);
    }

    @Override
    public void paymentRecorded(Order order, Payment payment, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        LedgerEvent event = switch (payment.source()) {
            case MONEY -> LedgerEvent.CUSTOMER_PAYMENT;
            case ADVANCE -> LedgerEvent.CUSTOMER_ADVANCE_APPLIED;
            case CREDIT -> LedgerEvent.CUSTOMER_CREDIT_APPLIED;
            case RECEIPT -> throw new IllegalStateException("The receipt posts its own allocations");
        };
        JournalDraft draft = new JournalDraft(date, event, PAYMENT, payment.id(), paymentKey(payment.id()),
                "Payment on " + order.reference());
        fundingSide(draft, order, payment, payment.amount());
        changeOrderBalance(draft, order, payment.amount().negate());
        journals.post(draft);
    }

    @Override
    public void paymentVoided(Order order, Payment payment, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_PAYMENT_VOIDED, PAYMENT, payment.id(),
                "payment-void:" + payment.id(), "Payment voided on " + order.reference()).reverses(paymentKey(payment.id()));
        fundingSide(draft, order, payment, payment.amount().negate());
        changeOrderBalance(draft, order, payment.amount());
        journals.post(draft);
    }

    @Override
    public void receiptRecorded(Receipt receipt, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_PAYMENT, RECEIPT, receipt.id(), receiptKey(receipt.id()),
                "Customer receipt " + receipt.number());
        receiptLines(draft, receipt, 1);
        journals.post(draft);
    }

    @Override
    public void receiptVoided(Receipt receipt, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_PAYMENT_VOIDED, RECEIPT, receipt.id(),
                "receipt-void:" + receipt.id(), "Customer receipt " + receipt.number() + " voided").reverses(receiptKey(receipt.id()));
        receiptLines(draft, receipt, -1);
        journals.post(draft);
    }

    @Override
    public void returnReceived(Return returnOrder, UUID returnLineId, LocalDate date, BigDecimal credit, BigDecimal cost) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_RETURN_RECEIVED, RETURN, returnOrder.id(),
                "return-line:" + returnLineId, "Goods returned on " + returnOrder.reference());
        draft.add(SALES_RETURNS, credit, returnOrder.customerId(), null);
        draft.add(CUSTOMER_CREDIT, credit.negate(), returnOrder.customerId(), null);
        draft.add(INVENTORY, cost, null, null);
        draft.add(COST_OF_GOODS_SOLD, cost.negate(), returnOrder.customerId(), null);
        journals.post(draft);
    }

    @Override
    public void restockingFeeChanged(Return returnOrder, LocalDate date, BigDecimal change) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.RESTOCKING_FEE, RETURN, returnOrder.id(),
                journals.nextKey("restocking-fee:" + returnOrder.id()), "Restocking fee on " + returnOrder.reference());
        draft.add(CUSTOMER_CREDIT, change, returnOrder.customerId(), null);
        draft.add(OTHER_INCOME, change.negate(), returnOrder.customerId(), null);
        journals.post(draft);
    }

    @Override
    public void returnSettled(Return returnOrder, Settlement settlement, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_RETURN_SETTLED, RETURN, returnOrder.id(),
                settlementKey(settlement.id()), "Settlement of " + returnOrder.reference());
        moneySide(draft, settlement.moneyAccountId(), settlement.amount(), returnOrder.customerId(), null);
        draft.add(CUSTOMER_CREDIT, settlement.amount().negate(), returnOrder.customerId(), null);
        journals.post(draft);
    }

    @Override
    public void returnSettlementVoided(Return returnOrder, Settlement settlement, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_RETURN_SETTLEMENT_VOIDED, RETURN, returnOrder.id(),
                "return-settlement-void:" + settlement.id(), "Settlement of " + returnOrder.reference() + " voided")
                .reverses(settlementKey(settlement.id()));
        moneySide(draft, settlement.moneyAccountId(), settlement.amount().negate(), returnOrder.customerId(), null);
        draft.add(CUSTOMER_CREDIT, settlement.amount(), returnOrder.customerId(), null);
        journals.post(draft);
    }

    private void receiptLines(JournalDraft draft, Receipt receipt, int sign) {
        BigDecimal factor = BigDecimal.valueOf(sign);
        BigDecimal unallocated = receipt.amount();
        moneySide(draft, receipt.moneyAccountId(), receipt.amount().multiply(factor), receipt.customerId(), null);
        for (Allocation allocation : receipt.allocations()) {
            changeOrderBalance(draft, allocation.order(), allocation.amount().multiply(factor).negate());
            unallocated = unallocated.subtract(allocation.amount());
        }
        draft.add(CUSTOMER_ADVANCES, unallocated.multiply(factor).negate(), receipt.customerId(), null);
    }

    private void fundingSide(JournalDraft draft, Order order, Payment payment, BigDecimal amount) {
        switch (payment.source()) {
            case MONEY -> moneySide(draft, payment.moneyAccountId(), amount, order.customerId(), order.id());
            case RECEIPT, ADVANCE -> draft.add(CUSTOMER_ADVANCES, amount, order.customerId(), null);
            case CREDIT -> draft.add(CUSTOMER_CREDIT, amount, order.customerId(), null);
        }
    }

    /**
     * A payment from before the start date has no journal, and the opening cash was counted separately. Voiding it
     * therefore corrects opening equity instead of a cash or bank account.
     */
    private void moneySide(JournalDraft draft, UUID moneyAccountId, BigDecimal amount, UUID partnerId, UUID orderId) {
        if (draft.reversesEventKey != null && !journals.isPosted(draft.reversesEventKey)) {
            draft.add(OPENING_EQUITY, amount, partnerId, orderId);
            return;
        }
        UUID accountId = moneyAccountRepository.findById(moneyAccountId)
                .orElseThrow(() -> new IllegalStateException("Money account not found: " + moneyAccountId)).getLedgerAccountId();
        draft.addMoney(accountId, amount, partnerId, orderId, CashFlowCategory.OPERATING);
    }

    /**
     * Changes what the customer owes on an order. A balance above zero is a receivable and a balance below zero is an
     * advance. The change is split by the balance before and after it, so the sequence of shipments, payments, and
     * voids does not matter.
     */
    private void changeOrderBalance(JournalDraft draft, Order order, BigDecimal change) {
        BigDecimal before = lineRepository.netDebit(order.id(), List.of(ACCOUNTS_RECEIVABLE, CUSTOMER_ADVANCES));
        BigDecimal after = before.add(change);
        draft.add(ACCOUNTS_RECEIVABLE, after.max(BigDecimal.ZERO).subtract(before.max(BigDecimal.ZERO)), order.customerId(), order.id());
        draft.add(CUSTOMER_ADVANCES, after.min(BigDecimal.ZERO).subtract(before.min(BigDecimal.ZERO)), order.customerId(), order.id());
    }

    private static String paymentKey(UUID id) {
        return "payment:" + id;
    }

    private static String receiptKey(UUID id) {
        return "receipt:" + id;
    }

    private static String settlementKey(UUID id) {
        return "return-settlement:" + id;
    }
}
