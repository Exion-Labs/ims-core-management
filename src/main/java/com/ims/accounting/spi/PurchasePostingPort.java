package com.ims.accounting.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Records purchases, supplier payments, and supplier returns in the ledger. Every method runs in the transaction of
 * the business action, with the purchase order concerned already locked, and does nothing until the books have started.
 */
public interface PurchasePostingPort {

    record Order(UUID id, String reference, UUID supplierId) {}

    record Return(UUID id, String reference, UUID supplierId) {}

    record Payment(UUID id, boolean withSupplierCredit, BigDecimal amount, UUID moneyAccountId) {}

    /**
     * @param stockValue the value of the lots created
     * @param extraCosts extra lines that became payable with this receipt
     */
    void goodsReceived(Order order, LocalDate date, BigDecimal stockValue, BigDecimal extraCosts);

    /** An extra line added after goods were received. */
    void extraCostAdded(Order order, UUID extraLineId, LocalDate date, BigDecimal amount);

    /** The cent by which the total of a closed order differs from the value already recorded. */
    void orderRounded(Order order, LocalDate date, BigDecimal difference);

    void paymentRecorded(Order order, Payment payment, LocalDate date);

    /**
     * @param returnedThrough the account the money went back through, or null when the payment was entered by mistake
     */
    void paymentVoided(Order order, Payment payment, UUID returnedThrough, LocalDate date);

    /**
     * @param debit the amount the supplier owes for the goods, including goods to be replaced
     * @param cost  the book value of the goods
     */
    void returnSent(Return returnOrder, LocalDate date, BigDecimal debit, BigDecimal cost);

    void replacementReceived(Return returnOrder, LocalDate date, BigDecimal value);

    void refundReceived(Return returnOrder, UUID settlementId, BigDecimal amount, UUID moneyAccountId, LocalDate date);

    void refundVoided(Return returnOrder, UUID settlementId, BigDecimal amount, UUID moneyAccountId, UUID returnedThrough,
                      LocalDate date);
}
