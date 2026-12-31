package com.ims.manufacturing.infrastructure.adapter;

import com.ims.manufacturing.infrastructure.persistence.BuildAllocationRepository;
import com.ims.stock.spi.StockReservationPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.UUID;

@Component
public class BuildStockReservationAdapter implements StockReservationPort {

    private final BuildAllocationRepository allocationRepository;

    public BuildStockReservationAdapter(BuildAllocationRepository allocationRepository) {
        this.allocationRepository = allocationRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasOpenReservation(Collection<UUID> stockItemIds) {
        return allocationRepository.existsByStockItemIdInAndConsumedFalse(stockItemIds);
    }
}
