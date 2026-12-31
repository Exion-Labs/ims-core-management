package com.ims.partner.spi;

import java.util.UUID;

/** Public command port used by checkout to find or create the customer that a bill belongs to. */
public interface CustomerProvisioningPort {

    /** Returns the tenant's shared walk-in customer, creating it on first use. */
    UUID ensureWalkInCustomer();

    UUID createCustomer(String name, String phone);

    boolean isWalkInCustomer(UUID customerId);
}
