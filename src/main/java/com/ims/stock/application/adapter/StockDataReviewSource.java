package com.ims.stock.application.adapter;

import com.ims.accounting.spi.DataReviewSource;
import com.ims.accounting.spi.DataReviewType;
import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.AuditCategory;
import com.ims.common.audit.AuditEntityType;
import com.ims.stock.application.StockCostAccess;
import com.ims.stock.application.StockService;
import com.ims.stock.domain.model.StockItem;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class StockDataReviewSource implements DataReviewSource {

    private final StockService stockService;
    private final StockItemRepository stockItemRepository;
    private final CatalogReadPort catalogReadPort;

    public StockDataReviewSource(
            StockService stockService, StockItemRepository stockItemRepository, CatalogReadPort catalogReadPort
    ) {
        this.stockService = stockService;
        this.stockItemRepository = stockItemRepository;
        this.catalogReadPort = catalogReadPort;
    }

    @Override
    public Set<DataReviewType> types() {
        return Set.of(DataReviewType.LOT_ZERO_COST, DataReviewType.LOT_MERGED_COST);
    }

    @Override
    public String requiredPermission() {
        return StockCostAccess.COST;
    }

    /** Only stock that is still owned matters, because the books start with the stock on hand. */
    @Override
    public Map<UUID, Details> describe(DataReviewType type, Collection<UUID> ids) {
        List<StockItem> lots = stockItemRepository.findOwnedByIdIn(ids).stream()
                .filter(s -> type == DataReviewType.LOT_MERGED_COST
                        || s.getPurchasePrice() != null && s.getPurchasePrice().signum() == 0)
                .toList();
        var parts = catalogReadPort.getPartSummaries(lots.stream().map(StockItem::getPartId).distinct().toList());
        Map<UUID, Details> result = new LinkedHashMap<>();
        for (StockItem lot : lots) {
            CatalogReadPort.PartSummary part = parts.get(lot.getPartId());
            String lotLabel = lot.getSerialNumber() != null ? lot.getSerialNumber() : lot.getBatchCode();
            result.put(lot.getId(), new Details(AuditCategory.STOCK_VALUE, AuditEntityType.STOCK_ITEM, lot.getId(),
                    part.ipn(), lotLabel != null ? part.name() + " \u00b7 " + lotLabel : part.name(),
                    lot.getQuantity(), lot.getPurchasePrice(), lot.getBookValue(), lot.getCurrency()));
        }
        return result;
    }

    @Override
    public void correct(DataReviewType type, UUID id, BigDecimal price, String reason) {
        stockService.correctCost(id, new StockService.ChangeStockCostCommand(price, reason));
    }
}
