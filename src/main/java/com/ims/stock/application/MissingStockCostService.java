package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.catalog.spi.PartCostPricePort;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.shared.exception.ValidationException;
import com.ims.stock.domain.model.StockItem;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Enters the cost of many stock lots that were saved without one. A cost that exists is never changed here. */
@Service
@RequiresFeature(Feature.STOCK)
public class MissingStockCostService {

    /**
     * The lots of one part that have no cost.
     *
     * @param unitsInStock  units that count toward the stock value
     * @param unitsSold     units already shipped to customers
     * @param costPrice     cost price in the catalog, or null if there is none
     * @param priceCurrency currency of the catalog prices
     */
    public record MissingCostPartView(
            UUID partId,
            String partIpn,
            String partName,
            String partUnit,
            BigDecimal unitsInStock,
            BigDecimal unitsSold,
            List<UUID> stockItemIds,
            BigDecimal costPrice,
            BigDecimal sellingPrice,
            String priceCurrency
    ) {}

    public record PartCost(
            @NotNull(message = "partId is required") UUID partId,
            @NotNull(message = "unitCost is required (enter 0 only if the goods were free)")
            @PositiveOrZero(message = "unitCost must be >= 0")
            @Digits(integer = 13, fraction = 6)
            BigDecimal unitCost,
            @NotEmpty(message = "stockItemIds is required") @Size(max = 5000) List<@NotNull UUID> stockItemIds
    ) {}

    public record EnterMissingCostsCommand(
            @NotEmpty(message = "costs is required") @Size(max = 5000) List<@NotNull @Valid PartCost> costs,
            @NotBlank(message = "reason is required") @Size(max = 500) String reason
    ) {}

    /** @param skipped lots that changed after the user opened the list, for example because they now have a cost */
    public record EnterMissingCostsResult(int saved, int skipped, int partPricesSaved) {}

    private final StockItemRepository stockItemRepository;
    private final StockService stockService;
    private final CatalogReadPort catalogReadPort;
    private final PartCostPricePort partCostPricePort;
    private final CurrencyConversionPort currencyConversionPort;

    public MissingStockCostService(
            StockItemRepository stockItemRepository,
            StockService stockService,
            CatalogReadPort catalogReadPort,
            PartCostPricePort partCostPricePort,
            CurrencyConversionPort currencyConversionPort
    ) {
        this.stockItemRepository = stockItemRepository;
        this.stockService = stockService;
        this.catalogReadPort = catalogReadPort;
        this.partCostPricePort = partCostPricePort;
        this.currencyConversionPort = currencyConversionPort;
    }

    @Transactional(readOnly = true)
    public List<MissingCostPartView> listMissingCosts() {
        Map<UUID, List<StockItem>> lotsByPart = stockItemRepository.findWithoutCost().stream()
                .filter(MissingStockCostService::needsCost)
                .collect(Collectors.groupingBy(StockItem::getPartId));
        Map<UUID, CatalogReadPort.PartSummary> parts = catalogReadPort.getPartSummaries(lotsByPart.keySet());
        Map<UUID, CatalogReadPort.PartPrices> prices = catalogReadPort.getPartPrices(lotsByPart.keySet());
        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        return lotsByPart.entrySet().stream()
                .filter(e -> parts.containsKey(e.getKey()))
                .map(e -> {
                    CatalogReadPort.PartSummary part = parts.get(e.getKey());
                    CatalogReadPort.PartPrices price = prices.get(e.getKey());
                    List<StockItem> lots = e.getValue();
                    return new MissingCostPartView(
                            part.id(), part.ipn(), part.name(), part.unit(),
                            units(lots, false), units(lots, true),
                            lots.stream().map(StockItem::getId).toList(),
                            price == null ? null : price.costPrice(),
                            price == null ? null : price.sellingPrice(),
                            price == null || price.currency() == null ? baseCurrency : price.currency()
                    );
                })
                .sorted(Comparator.comparing(MissingCostPartView::partIpn).thenComparing(MissingCostPartView::partId))
                .toList();
    }

    /**
     * Saves all costs or, if the request is invalid, none of them.
     *
     * @param savePartPrices whether the cost is also saved as the cost price of parts that have none
     */
    @Transactional
    public EnterMissingCostsResult enterMissingCosts(EnterMissingCostsCommand cmd, boolean savePartPrices) {
        Map<UUID, PartCost> costByLot = new HashMap<>();
        for (PartCost cost : cmd.costs()) {
            for (UUID lotId : cost.stockItemIds()) {
                if (costByLot.put(lotId, cost) != null) {
                    throw new ValidationException("Each stock item can be listed only once: " + lotId);
                }
            }
        }

        Set<UUID> changedParts = new HashSet<>();
        int saved = 0;
        for (StockItem lot : stockItemRepository.findAllByIdInForUpdateOrderByIdAsc(costByLot.keySet())) {
            PartCost cost = costByLot.get(lot.getId());
            if (!lot.getPartId().equals(cost.partId())) {
                throw new ValidationException("Stock item " + lot.getId() + " does not belong to part " + cost.partId());
            }
            if (lot.getPurchasePrice() != null || !needsCost(lot)) {
                continue;
            }
            stockService.changeCost(lot, new StockService.ChangeStockCostCommand(cost.unitCost(), cmd.reason()));
            changedParts.add(lot.getPartId());
            saved++;
        }

        int partPrices = 0;
        if (savePartPrices) {
            for (PartCost cost : cmd.costs()) {
                // Zero means that this stock was free. It does not say what the part normally costs.
                if (cost.unitCost().signum() > 0 && changedParts.remove(cost.partId())
                        && partCostPricePort.fillMissingCostPrice(cost.partId(), cost.unitCost())) {
                    partPrices++;
                }
            }
        }
        return new EnterMissingCostsResult(saved, costByLot.size() - saved, partPrices);
    }

    /** Stock that the business owns, and stock that it sold, because the profit on the sale depends on the cost. */
    private static boolean needsCost(StockItem lot) {
        return lot.isOwned() || isSold(lot);
    }

    private static boolean isSold(StockItem lot) {
        return lot.getCustomerId() != null && lot.getQuantity().signum() > 0
                && !StockItem.Status.RETURNED.name().equals(lot.getStatus());
    }

    private static BigDecimal units(List<StockItem> lots, boolean sold) {
        return lots.stream().filter(l -> isSold(l) == sold).map(StockItem::getQuantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
