package com.ims.accounting.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Records changes to stock value that no order, return, or receipt explains. The lot must be locked. It does nothing
 * until the books have started.
 */
public interface StockPostingPort {

    enum Cause {
        /** Found, counted, or added by hand. */
        FOUND,
        /** Brought in by the owner. */
        OWNER,
        /** Lost, damaged beyond use, removed, or counted short. */
        LOST,
        COST_CORRECTED,
        WRITTEN_DOWN,
        /** The missing cost of goods that a customer returned was entered. */
        RETURN_COST_ENTERED
    }

    /**
     * @param change     positive when the value rises and negative when it falls
     * @param customerId the customer who already has the goods, so the cost of goods sold changes instead of stock;
     *                   null while the business still has them
     */
    void valueChanged(UUID stockItemId, UUID partId, String item, Cause cause, LocalDate date, BigDecimal change, UUID customerId);
}
