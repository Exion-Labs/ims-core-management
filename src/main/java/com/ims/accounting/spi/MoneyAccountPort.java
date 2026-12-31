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

    /**
     * Checks the account chosen when a payment is voided.
     *
     * @param originalAccountId the account of the payment, or null
     * @param returnedThrough   the account that the money went back through, when a check was returned or the money was
     *                          paid back; null when the payment was entered by mistake
     * @throws com.ims.shared.exception.ValidationException also when the payment was a check and no account is chosen
     */
    void checkVoid(UUID originalAccountId, UUID returnedThrough, boolean movedMoney);
}
