package com.ims.stock.application;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Decides who may see or enter the cost of a stock lot.
 * Apply it to responses and user input only: internal callers always need the real cost.
 */
public final class StockCostAccess {

    public static final String COST = "STOCK:COST";
    private static final String FINANCE = "FINANCE:VIEW";

    private StockCostAccess() {
    }

    public static boolean canView() {
        return has(COST) || has(FINANCE);
    }

    public static boolean canEdit() {
        return has(COST);
    }

    public static boolean canViewOrders() {
        return has("ORDER:VIEW");
    }

    public static boolean canEditParts() {
        return has("PART:UPDATE");
    }

    /** Removes the cost from a lot that is about to be returned to a user who may not see it. */
    public static StockService.StockItemView forCurrentUser(StockService.StockItemView v) {
        if (v == null || canView()) {
            return v;
        }
        return new StockService.StockItemView(
                v.id(), v.partId(), v.partIpn(), v.partName(), v.partUnit(), v.partTrackable(),
                v.locationId(), v.locationName(), v.locationPathString(), v.parentItemId(),
                v.installedInId(), v.customerId(), v.quantity(), v.serialNumber(), v.batchCode(),
                v.status(), v.expiryDate(), null, null, v.packaging(),
                v.building(), v.customBarcode(), v.createdAt(), v.updatedAt()
        );
    }

    private static boolean has(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }
}
