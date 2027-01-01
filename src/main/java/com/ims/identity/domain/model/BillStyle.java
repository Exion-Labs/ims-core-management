package com.ims.identity.domain.model;

import com.ims.shared.exception.ValidationException;

import java.util.Locale;

/** The layout of the customer bill. Each tenant chooses one in its organization settings. */
public enum BillStyle {
    STANDARD,
    CASH_CREDIT_MEMO;

    public static BillStyle fromString(String value) {
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("billStyle must be STANDARD or CASH_CREDIT_MEMO");
        }
    }
}
