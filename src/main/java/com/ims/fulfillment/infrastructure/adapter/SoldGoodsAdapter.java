package com.ims.fulfillment.infrastructure.adapter;

import com.ims.accounting.spi.SoldGoodsPort;
import com.ims.fulfillment.infrastructure.persistence.SalesOrderAllocationRepository;
import com.ims.stock.spi.StockReadPort;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

@Component
public class SoldGoodsAdapter implements SoldGoodsPort {

    private final SalesOrderAllocationRepository allocationRepository;
    private final StockReadPort stockReadPort;

    public SoldGoodsAdapter(SalesOrderAllocationRepository allocationRepository, StockReadPort stockReadPort) {
        this.allocationRepository = allocationRepository;
        this.stockReadPort = stockReadPort;
    }

    @Override
    public List<String> findOrdersWithoutCost(LocalDate from, LocalDate to) {
        var shipped = allocationRepository.findShippedWithoutCost(from, to);
        if (shipped.isEmpty()) {
            return List.of();
        }
        // The cost can have been entered on the lot after the shipment. A lot that came back in full holds no quantity.
        var lots = stockReadPort.getStockItemSnapshots(shipped.stream().map(SalesOrderAllocationRepository.ShippedLot::stockItemId).distinct().toList());
        return shipped.stream().filter(s -> {
            var lot = lots.get(s.stockItemId());
            return lot != null && lot.purchasePrice() == null && lot.customerId() != null && lot.quantity().signum() > 0;
        }).map(SalesOrderAllocationRepository.ShippedLot::orderReference).distinct().sorted().toList();
    }
}
