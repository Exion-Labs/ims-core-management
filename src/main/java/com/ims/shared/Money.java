package com.ims.shared;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Rounding rules: monetary amounts have two decimal places and unit prices have six, both rounded half up. */
public final class Money {

    public static final int SCALE = 2;
    public static final int UNIT_PRICE_SCALE = 6;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;
    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(SCALE);

    private Money() {
    }

    /** Rounds an amount to two decimal places. A null amount is treated as zero. */
    public static BigDecimal round(BigDecimal amount) {
        return amount == null ? ZERO : amount.setScale(SCALE, ROUNDING);
    }

    public static BigDecimal amount(BigDecimal quantity, BigDecimal unitPrice) {
        return round(quantity.multiply(unitPrice));
    }

    public static BigDecimal unitPrice(BigDecimal total, BigDecimal quantity) {
        return total.divide(quantity, UNIT_PRICE_SCALE, ROUNDING);
    }
}
