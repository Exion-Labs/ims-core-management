package com.ims.accounting.spi;

import java.util.UUID;

/** Checks the cash or bank account chosen for a payment. */
public interface MoneyAccountPort {

    /**
     * @param movesMoney false when credit or an advance is used, which needs no account
     * @throws com.ims.shared.exception.ValidationException when an account is missing after the books have started,
     *         is not active, or does not apply
     */
    void check(UUID moneyAccountId, boolean movesMoney);
}
