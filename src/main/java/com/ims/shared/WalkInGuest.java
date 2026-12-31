package com.ims.shared;

import com.ims.shared.exception.ValidationException;

import java.util.UUID;

/** The person on a walk-in order. The order itself refers to the shared company record of the tenant. */
public record WalkInGuest(String name, String phone) {

    /**
     * Reads the party of a new order, which is either a registered company or a walk-in person.
     *
     * @param party the word used in messages, "customer" or "supplier"
     * @return the walk-in person, or null when the request names a registered company
     */
    public static WalkInGuest fromRequest(UUID companyId, String name, String phone, boolean saveAsCompany, String party) {
        String guestName = trimToNull(name);
        String guestPhone = trimToNull(phone);
        if (companyId != null) {
            if (guestName != null || guestPhone != null || saveAsCompany) {
                throw new ValidationException("Send either a registered " + party + " or walk-in details, not both.");
            }
            return null;
        }
        if (guestName == null) {
            throw new ValidationException("Select a " + party + " or enter the walk-in name.");
        }
        return new WalkInGuest(guestName, guestPhone);
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
