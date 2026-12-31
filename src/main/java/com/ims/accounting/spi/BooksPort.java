package com.ims.accounting.spi;

/** Tells other modules whether the ledger is in use for the current tenant. */
public interface BooksPort {

    boolean isStarted();

    /** @throws com.ims.shared.exception.BusinessRuleException when the books have started */
    void requireNotStarted(String message);
}
