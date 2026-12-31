package com.ims.catalog.spi;

import java.util.UUID;

/**
 * Outbound read port from catalog to purchasing.
 * Implemented by com.ims.purchasing.infrastructure.adapter.PurchasingPartUsageAdapter
 * so the module dependency stays acyclic (purchasing -> catalog.spi).
 */
public interface PartPurchaseUsagePort {

    /** True when an open purchase order (including pending and on-hold orders) has a line for the part that is not fully received. */
    boolean hasUnreceivedPurchaseLines(UUID partId);
}
