package com.ims.accounting.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Records sales, customer payments, and customer returns in the ledger. Every method runs in the transaction of the
 * business action, with the sales orders concerned already locked, and does nothing until the books have started.
 */
public interface SalesPostingPort {

    record Order(UUID id, String reference, UUID customerId) {}

    /** @param cost the known cost of the goods, or zero for services and while the cost is unknown */
    record Item(UUID partId, BigDecimal revenue, BigDecimal cost) {}

    record Return(UUID id, String reference, UUID customerId) {}

    /** What the payment was made with. RECEIPT is the part of a customer receipt that was allocated to the order. */
    enum PaymentSource { MONEY, RECEIPT, ADVANCE, CREDIT }

    record Payment(UUID id, PaymentSource source, BigDecimal amount, UUID moneyAccountId) {}

    record Allocation(Order order, BigDecimal amount) {}

    /**
     * The amount equals the allocations plus the part that is not allocated to an order.
     *
     * @param creditNote true when the price was reduced and no money was received
     */
    record Receipt(UUID id, String number, UUID customerId, BigDecimal amount, boolean creditNote, UUID moneyAccountId,
                   List<Allocation> allocations) {}

    record Refund(UUID id, String receiptNumber, UUID customerId, BigDecimal amount, UUID moneyAccountId) {}

    /** The amount is positive when the customer pays and negative when the customer is refunded. */
    record Settlement(UUID id, BigDecimal amount, UUID moneyAccountId) {}

    void goodsShipped(Order order, UUID shipmentId, String shipmentReference, LocalDate date, List<Item> items);

    void servicesDelivered(Order order, LocalDate date, List<Item> items);

    void serviceDeliveryUndone(Order order, LocalDate date, List<Item> items);

    /** The cent by which the total of a closed order differs from the revenue already recorded, added to the last item. */
    void orderRounded(Order order, LocalDate date, UUID partId, BigDecimal difference);

    void paymentRecorded(Order order, Payment payment, LocalDate date);

    /**
     * @param returnedThrough the account the money went back through, or null when the payment was entered by mistake
     */
    void paymentVoided(Order order, Payment payment, UUID returnedThrough, LocalDate date);

    void receiptRecorded(Receipt receipt, LocalDate date);

    /** @param receipt with only the allocations that were still active */
    void receiptVoided(Receipt receipt, UUID returnedThrough, LocalDate date);

    /** Unused credit of a receipt or credit note, paid back to the customer. */
    void creditRefunded(Refund refund, LocalDate date);

    void creditRefundVoided(Refund refund, UUID returnedThrough, LocalDate date);

    void returnReceived(Return returnOrder, UUID returnLineId, UUID partId, LocalDate date, BigDecimal credit, BigDecimal cost);

    /** @param change positive when the fee is charged and negative when it is taken back */
    void restockingFeeChanged(Return returnOrder, LocalDate date, BigDecimal change);

    void returnSettled(Return returnOrder, Settlement settlement, LocalDate date);

    void returnSettlementVoided(Return returnOrder, Settlement settlement, UUID returnedThrough, LocalDate date);
}
