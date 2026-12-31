package com.ims.accounting.application;

import com.ims.accounting.domain.model.LedgerEvent;
import com.ims.accounting.infrastructure.persistence.JournalLineRepository;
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
    private final PostingSupport support;

    public SalesPostingService(JournalPostingService journals, JournalLineRepository lineRepository, PostingSupport support) {
        this.journals = journals;
        this.lineRepository = lineRepository;
        this.support = support;
    }

    @Override
    public void goodsShipped(Order order, UUID shipmentId, String shipmentReference, LocalDate date, List<Item> items) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.GOODS_SHIPPED, ORDER, order.id(), "shipment:" + shipmentId,
                "Shipment " + shipmentReference + " of " + order.reference());
        changeOrderBalance(draft, order, revenue(items));
        BigDecimal cost = BigDecimal.ZERO;
        for (Item item : items) {
            draft.addPart(SALES, item.revenue().negate(), order.customerId(), order.id(), item.partId());
            draft.addPart(COST_OF_GOODS_SOLD, item.cost(), order.customerId(), order.id(), item.partId());
            cost = cost.add(item.cost());
        }
        draft.add(INVENTORY, cost.negate(), null, order.id());
        journals.post(draft);
    }

    @Override
    public void servicesDelivered(Order order, LocalDate date, List<Item> items) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SERVICES_DELIVERED, ORDER, order.id(),
                journals.nextKey("services:" + order.id()), "Services delivered on " + order.reference());
        changeOrderBalance(draft, order, revenue(items));
        items.forEach(i -> draft.addPart(SALES, i.revenue().negate(), order.customerId(), order.id(), i.partId()));
        journals.post(draft);
    }

    /** Services delivered before the start date are part of the opening balances, so they are not taken out of sales. */
    @Override
    public void serviceDeliveryUndone(Order order, LocalDate date, List<Item> items) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        BigDecimal left = lineRepository.netDebit(order.id(), List.of(SALES), List.of(LedgerEvent.SERVICES_DELIVERED,
                LedgerEvent.SERVICE_DELIVERY_UNDONE, LedgerEvent.ORDER_ROUNDING)).negate().max(BigDecimal.ZERO);
        JournalDraft draft = new JournalDraft(date, LedgerEvent.SERVICE_DELIVERY_UNDONE, ORDER, order.id(),
                journals.nextKey("services-undone:" + order.id()), "Service delivery undone on " + order.reference());
        changeOrderBalance(draft, order, revenue(items).negate());
        for (Item item : items) {
            BigDecimal fromSales = item.revenue().min(left);
            left = left.subtract(fromSales);
            draft.addPart(SALES, fromSales, order.customerId(), order.id(), item.partId());
            draft.add(OPENING_EQUITY, item.revenue().subtract(fromSales), order.customerId(), order.id());
        }
        journals.post(draft);
    }

    @Override
    public void orderRounded(Order order, LocalDate date, UUID partId, BigDecimal difference) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.ORDER_ROUNDING, ORDER, order.id(),
                journals.nextKey("order-rounding:" + order.id()), "Rounding difference on " + order.reference());
        changeOrderBalance(draft, order, difference);
        draft.addPart(SALES, difference.negate(), order.customerId(), order.id(), partId);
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
        fundingSide(draft, order, payment, null, payment.amount());
        changeOrderBalance(draft, order, payment.amount().negate());
        journals.post(draft);
    }

    @Override
    public void paymentVoided(Order order, Payment payment, UUID returnedThrough, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_PAYMENT_VOIDED, PAYMENT, payment.id(),
                "payment-void:" + payment.id(), "Payment voided on " + order.reference()).reverses(paymentKey(payment.id()));
        fundingSide(draft, order, payment, returnedThrough, payment.amount().negate());
        changeOrderBalance(draft, order, payment.amount());
        journals.post(draft);
    }

    @Override
    public void receiptRecorded(Receipt receipt, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, receipt.creditNote() ? LedgerEvent.PRICE_REDUCTION : LedgerEvent.CUSTOMER_PAYMENT,
                RECEIPT, receipt.id(), receiptKey(receipt.id()), describe(receipt));
        receiptLines(draft, receipt, null, 1);
        journals.post(draft);
    }

    @Override
    public void receiptVoided(Receipt receipt, UUID returnedThrough, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, receipt.creditNote() ? LedgerEvent.PRICE_REDUCTION_VOIDED : LedgerEvent.CUSTOMER_PAYMENT_VOIDED,
                RECEIPT, receipt.id(), "receipt-void:" + receipt.id(), describe(receipt) + " voided").reverses(receiptKey(receipt.id()));
        receiptLines(draft, receipt, returnedThrough, -1);
        journals.post(draft);
    }

    @Override
    public void creditRefunded(Refund refund, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_ADVANCE_REFUNDED, RECEIPT, refund.id(), refundKey(refund.id()),
                "Credit of " + refund.receiptNumber() + " paid back");
        support.moneySide(draft, refund.moneyAccountId(), null, refund.amount().negate(), refund.customerId(), null);
        draft.add(CUSTOMER_ADVANCES, refund.amount(), refund.customerId(), null);
        journals.post(draft);
    }

    @Override
    public void creditRefundVoided(Refund refund, UUID returnedThrough, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_ADVANCE_REFUND_VOIDED, RECEIPT, refund.id(),
                "receipt-refund-void:" + refund.id(), "Credit of " + refund.receiptNumber() + " paid back, voided")
                .reverses(refundKey(refund.id()));
        support.moneySide(draft, refund.moneyAccountId(), returnedThrough, refund.amount(), refund.customerId(), null);
        draft.add(CUSTOMER_ADVANCES, refund.amount().negate(), refund.customerId(), null);
        journals.post(draft);
    }

    @Override
    public void returnReceived(Return returnOrder, UUID returnLineId, UUID partId, LocalDate date, BigDecimal credit, BigDecimal cost) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_RETURN_RECEIVED, RETURN, returnOrder.id(),
                "return-line:" + returnLineId, "Goods returned on " + returnOrder.reference());
        draft.addPart(SALES_RETURNS, credit, returnOrder.customerId(), null, partId);
        draft.add(CUSTOMER_CREDIT, credit.negate(), returnOrder.customerId(), null);
        draft.add(INVENTORY, cost, null, null);
        draft.addPart(COST_OF_GOODS_SOLD, cost.negate(), returnOrder.customerId(), null, partId);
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
        support.moneySide(draft, settlement.moneyAccountId(), null, settlement.amount(), returnOrder.customerId(), null);
        draft.add(CUSTOMER_CREDIT, settlement.amount().negate(), returnOrder.customerId(), null);
        journals.post(draft);
    }

    @Override
    public void returnSettlementVoided(Return returnOrder, Settlement settlement, UUID returnedThrough, LocalDate date) {
        if (!journals.isOpenFor(date)) {
            return;
        }
        JournalDraft draft = new JournalDraft(date, LedgerEvent.CUSTOMER_RETURN_SETTLEMENT_VOIDED, RETURN, returnOrder.id(),
                "return-settlement-void:" + settlement.id(), "Settlement of " + returnOrder.reference() + " voided")
                .reverses(settlementKey(settlement.id()));
        support.moneySide(draft, settlement.moneyAccountId(), returnedThrough, settlement.amount().negate(), returnOrder.customerId(), null);
        draft.add(CUSTOMER_CREDIT, settlement.amount(), returnOrder.customerId(), null);
        journals.post(draft);
    }

    private void receiptLines(JournalDraft draft, Receipt receipt, UUID returnedThrough, int sign) {
        BigDecimal factor = BigDecimal.valueOf(sign);
        BigDecimal unallocated = receipt.amount();
        if (receipt.creditNote()) {
            draft.add(support.correctsOpening(draft) ? OPENING_EQUITY : SALES_RETURNS, receipt.amount().multiply(factor), receipt.customerId(), null);
        } else {
            support.moneySide(draft, receipt.moneyAccountId(), returnedThrough, receipt.amount().multiply(factor), receipt.customerId(), null);
        }
        for (Allocation allocation : receipt.allocations()) {
            changeOrderBalance(draft, allocation.order(), allocation.amount().multiply(factor).negate());
            unallocated = unallocated.subtract(allocation.amount());
        }
        draft.add(CUSTOMER_ADVANCES, unallocated.multiply(factor).negate(), receipt.customerId(), null);
    }

    private void fundingSide(JournalDraft draft, Order order, Payment payment, UUID returnedThrough, BigDecimal amount) {
        switch (payment.source()) {
            case MONEY -> support.moneySide(draft, payment.moneyAccountId(), returnedThrough, amount, order.customerId(), order.id());
            case RECEIPT, ADVANCE -> draft.add(CUSTOMER_ADVANCES, amount, order.customerId(), null);
            case CREDIT -> draft.add(CUSTOMER_CREDIT, amount, order.customerId(), null);
        }
    }

    private static BigDecimal revenue(List<Item> items) {
        return items.stream().map(Item::revenue).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private void changeOrderBalance(JournalDraft draft, Order order, BigDecimal change) {
        support.changeOrderBalance(draft, ACCOUNTS_RECEIVABLE, CUSTOMER_ADVANCES, order.customerId(), order.id(), change);
    }

    private static String describe(Receipt receipt) {
        return (receipt.creditNote() ? "Credit note " : "Customer receipt ") + receipt.number();
    }

    private static String refundKey(UUID id) {
        return "receipt-refund:" + id;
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
