package com.ims.partner.spi;

import java.util.UUID;

/** Public command port used by purchase orders for sellers that are not registered as suppliers. */
public interface SupplierProvisioningPort {

    /** Returns the tenant's shared walk-in supplier, creating it on first use. */
    UUID ensureWalkInSupplier();

    UUID createSupplier(String name, String phone);

    /** Returns the supplier part that links the item to the shared walk-in supplier, creating it on first use. */
    UUID ensureWalkInSupplierPart(UUID partId);
}
