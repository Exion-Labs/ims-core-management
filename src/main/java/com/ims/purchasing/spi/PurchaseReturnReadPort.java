package com.ims.purchasing.spi;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Read-only SPI for querying Supplier Returns (RTV) linked to Customer RMA lines
 * without coupling fulfillment directly to purchasing internals.
 */
public interface PurchaseReturnReadPort {

    record LinkedRtvLineSummary(
            UUID rtvId,
            String rtvReference,
            String rtvStatus,
            UUID rtvLineId,
            BigDecimal quantity
    ) {}

    Map<UUID, LinkedRtvLineSummary> findBySourceReturnOrderLineIds(Collection<UUID> rmaLineIds);
}
