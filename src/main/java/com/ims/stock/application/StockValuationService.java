package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.shared.Money;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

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

    /** @param value null when no lot of the item has a known cost */
    public record PartValueView(UUID partId, String ipn, String name, String unit, BigDecimal units, BigDecimal value, long lotsWithoutCost) {}

    private final StockItemRepository stockItemRepository;
    private final CurrencyConversionPort currencyConversionPort;
    private final CatalogReadPort catalogReadPort;

    public StockValuationService(StockItemRepository stockItemRepository, CurrencyConversionPort currencyConversionPort,
                                 CatalogReadPort catalogReadPort) {
        this.stockItemRepository = stockItemRepository;
        this.currencyConversionPort = currencyConversionPort;
        this.catalogReadPort = catalogReadPort;
    }

    /** The parts of the total value, highest first. */
    @Transactional(readOnly = true)
    public List<PartValueView> valueByPart() {
        var values = stockItemRepository.sumOwnedStockByPart();
        var parts = catalogReadPort.getPartSummaries(values.stream().map(StockItemRepository.PartStockValue::partId).toList());
        return values.stream().map(v -> {
            var part = parts.get(v.partId());
            return new PartValueView(v.partId(), part == null ? null : part.ipn(), part == null ? null : part.name(),
                    part == null ? null : part.unit(), v.units(), v.value(), v.lotCount() - v.valuedLotCount());
        }).sorted(Comparator.comparing(PartValueView::value, Comparator.nullsLast(Comparator.reverseOrder()))).toList();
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
