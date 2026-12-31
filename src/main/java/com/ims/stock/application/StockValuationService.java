package com.ims.stock.application;

import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.shared.Money;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

/** The only source of the stock value. Screens and reports must not calculate it themselves. */
@Service
public class StockValuationService {

    /**
     * @param totalValue      book value of owned lots with a known cost
     * @param totalUnits      units in all owned lots
     * @param lotsWithoutCost owned lots that are missing from the value because their cost is unknown
     */
    public record StockValuationView(
            String currency,
            BigDecimal totalValue,
            BigDecimal totalUnits,
            long lotCount,
            long lotsWithoutCost
    ) {}

    private final StockItemRepository stockItemRepository;
    private final CurrencyConversionPort currencyConversionPort;

    public StockValuationService(StockItemRepository stockItemRepository, CurrencyConversionPort currencyConversionPort) {
        this.stockItemRepository = stockItemRepository;
        this.currencyConversionPort = currencyConversionPort;
    }

    @Transactional(readOnly = true)
    public StockValuationView currentValue() {
        StockItemRepository.OwnedStockTotals totals = stockItemRepository.sumOwnedStock();
        return new StockValuationView(
                currencyConversionPort.getTenantBaseCurrency(),
                Money.round(totals.getTotalValue()),
                totals.getTotalUnits() != null ? totals.getTotalUnits() : BigDecimal.ZERO,
                totals.getLotCount(),
                totals.getLotCount() - totals.getValuedLotCount()
        );
    }
}
