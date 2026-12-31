package com.ims.accounting.spi;

/** Kinds of entries that a user must decide on before the books can start. */
public enum DataReviewType {
    CANCELLED_SALES_ORDER(Correction.RESTORE_BALANCE),
    CANCELLED_PURCHASE_ORDER(Correction.RESTORE_BALANCE),
    SALES_LINE_PRICE(Correction.ENTER_PRICE),
    PURCHASE_LINE_PRICE(Correction.ENTER_PRICE),
    PURCHASE_EXTRA_PRICE(Correction.ENTER_PRICE),
    CUSTOMER_RETURN_PRICE(Correction.ENTER_PRICE),
    SUPPLIER_RETURN_PRICE(Correction.ENTER_PRICE),
    LOT_ZERO_COST(Correction.ENTER_PRICE),
    LOT_MERGED_COST(Correction.ENTER_PRICE),
    SALES_PAYMENT_STATUS(Correction.RECALCULATE),
    PURCHASE_PAYMENT_STATUS(Correction.RECALCULATE);

    public enum Correction {
        RESTORE_BALANCE,
        ENTER_PRICE,
        /** Found by comparing saved and calculated values, so there is no saved entry and it cannot be kept as it is. */
        RECALCULATE
    }

    private final Correction correction;

    DataReviewType(Correction correction) {
        this.correction = correction;
    }

    public Correction correction() {
        return correction;
    }
}
