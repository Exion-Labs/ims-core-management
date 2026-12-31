package com.ims.purchasing.infrastructure.adapter;

import com.ims.catalog.spi.PartPurchaseUsagePort;
import com.ims.purchasing.infrastructure.persistence.PurchaseOrderLineItemRepository;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class PurchasingPartUsageAdapter implements PartPurchaseUsagePort {

    private final PurchaseOrderLineItemRepository lineItemRepository;

    public PurchasingPartUsageAdapter(PurchaseOrderLineItemRepository lineItemRepository) {
        this.lineItemRepository = lineItemRepository;
    }

    @Override
    public boolean hasUnreceivedPurchaseLines(UUID partId) {
        return lineItemRepository.existsUnreceivedOnOpenOrderByPartId(partId);
    }
}
