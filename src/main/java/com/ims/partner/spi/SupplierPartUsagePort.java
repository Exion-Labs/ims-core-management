package com.ims.partner.spi;

import java.util.UUID;

/**
 * Outbound port implemented by purchasing to check whether a supplier SKU is referenced by orders.
 */
public interface SupplierPartUsagePort {

    boolean isSupplierPartInUse(UUID supplierPartId);
}
