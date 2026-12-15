package com.ims.purchasing.infrastructure.adapter;

import com.ims.partner.spi.SupplierPartUsagePort;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class PurchasingSupplierPartUsageAdapter implements SupplierPartUsagePort {

    private final PurchaseOrderLineItemRepository lineItemRepository;

    public PurchasingSupplierPartUsageAdapter(PurchaseOrderLineItemRepository lineItemRepository) {
        this.lineItemRepository = lineItemRepository;
    }

    @Override
    public boolean isSupplierPartInUse(UUID supplierPartId) {
        return lineItemRepository.existsBySupplierPartId(supplierPartId);
    }
}
