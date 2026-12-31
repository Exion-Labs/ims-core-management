package com.ims.fulfillment.infrastructure.adapter;

import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.fulfillment.infrastructure.persistence.TransferOrderLineItemRepository;
import com.ims.stock.spi.StockReservationPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.UUID;

@Component
public class FulfillmentStockReservationAdapter implements StockReservationPort {

    private final SalesOrderAllocationRepository allocationRepository;
    private final TransferOrderLineItemRepository transferLineRepository;

    public FulfillmentStockReservationAdapter(SalesOrderAllocationRepository allocationRepository, TransferOrderLineItemRepository transferLineRepository) {
        this.allocationRepository = allocationRepository;
        this.transferLineRepository = transferLineRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasOpenReservation(Collection<UUID> stockItemIds) {
        return allocationRepository.existsByStockItemIdInAndShippedFalse(stockItemIds)
                || transferLineRepository.countOpenByStockItemIds(stockItemIds) > 0;
    }
}
