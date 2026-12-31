package com.ims.stock.spi;

import java.util.Collection;
import java.util.UUID;

/**
 * Outbound read port from stock to the modules that reserve lots (sales, transfers, builds, supplier returns).
 * Each module implements it, so the dependency stays acyclic.
 */
public interface StockReservationPort {

    /** True when an open document in the module still refers to any of the given lots. */
    boolean hasOpenReservation(Collection<UUID> stockItemIds);
}
