package com.ims.accounting.spi;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Current balances calculated from the operational records, without the ledger. Each module that owns such records
 * implements it. The opening balances are taken from it, and the nightly check compares it with the ledger.
 */
public interface BalanceSource {

    /** The value names where the balance is held. */
    enum Kind { SALES_ORDER, CUSTOMER_RECEIPT, CUSTOMER_RETURN, PURCHASE_ORDER, SUPPLIER_RETURN, STOCK }

    /**
     * @param amount  positive when it is something the business has or is owed, and negative when the business owes it
     * @param dueDate set for orders only
     */
    record Balance(Kind kind, BigDecimal amount, UUID partnerId, UUID documentId, String reference, LocalDate dueDate) {}

    /** Something that must be corrected before the books can start. */
    record Blocker(String code, String message, List<String> references) {}

    /** Records amounts that earlier versions did not save, so that the opening balances and later entries use the same ones. */
    default void prepare() {
    }

    /** Balances of zero are left out. */
    List<Balance> balances();

    default List<Blocker> blockers() {
        return List.of();
    }
}
