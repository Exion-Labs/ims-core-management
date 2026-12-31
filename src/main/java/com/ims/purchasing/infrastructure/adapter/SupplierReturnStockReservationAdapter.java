package com.ims.purchasing.infrastructure.adapter;

import com.ims.purchasing.infrastructure.persistence.PurchaseReturnLineItemRepository;
import com.ims.stock.spi.StockReservationPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.UUID;

@Component
public class SupplierReturnStockReservationAdapter implements StockReservationPort {

    private final PurchaseReturnLineItemRepository returnLineRepository;

    public SupplierReturnStockReservationAdapter(PurchaseReturnLineItemRepository returnLineRepository) {
        this.returnLineRepository = returnLineRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasOpenReservation(Collection<UUID> stockItemIds) {
        return returnLineRepository.countPendingByStockItemIds(stockItemIds) > 0;
    }
}
