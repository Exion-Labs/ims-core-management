package com.ims.shared.exception;

import java.math.BigDecimal;

/**
 * The order would take the customer above the credit limit. The amounts let the caller show the shortfall and
 * request an approval for the right amount.
 */
public class CreditLimitExceededException extends BusinessRuleException {

    /**
     * @param creditUsed   balances of the other issued orders less the available customer credit
     * @param orderBalance unpaid balance of this order in {@code currency}
     * @param approvalAmount the same balance in the order currency, which is the amount to approve
     */
    public record Details(
            String currency,
            BigDecimal creditLimit,
            BigDecimal creditUsed,
            BigDecimal orderBalance,
            BigDecimal exceededBy,
            BigDecimal approvalAmount
    ) {}

    private final Details details;

    public CreditLimitExceededException(String message, Details details) {
        super("CREDIT_LIMIT_EXCEEDED", message);
        this.details = details;
    }

    public Details getDetails() {
        return details;
    }
}
