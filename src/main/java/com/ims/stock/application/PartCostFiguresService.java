package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.shared.Money;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import com.ims.stock.spi.PartPurchaseHistoryPort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What a part cost according to its stock and purchases. The figures are for reference and never change the typed cost price. */
@Service
public class PartCostFiguresService {

    /** @param purchaseOrderId null, like the reference, when the user may not see orders */
    public record LastPurchaseView(BigDecimal unitCost, LocalDate receivedOn, UUID purchaseOrderId, String poReference) {}

    /**
     * @param currency         the base currency, in which stock costs are held
     * @param averageCost      null when no unit has a known cost
     * @param unitsWithoutCost owned units that are missing from the average
     * @param lastPurchase     null when nothing was received on a purchase order
     */
    public record PartCostFiguresView(
            String currency,
            BigDecimal averageCost,
            BigDecimal unitsWithCost,
            BigDecimal unitsWithoutCost,
            LastPurchaseView lastPurchase
    ) {}

    private final StockItemRepository stockItemRepository;
    private final CatalogReadPort catalogReadPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final EntitlementFacade entitlementFacade;
    private final Optional<PartPurchaseHistoryPort> purchaseHistoryPort;

    public PartCostFiguresService(StockItemRepository stockItemRepository, CatalogReadPort catalogReadPort,
                                  CurrencyConversionPort currencyConversionPort, EntitlementFacade entitlementFacade,
                                  Optional<PartPurchaseHistoryPort> purchaseHistoryPort) {
        this.stockItemRepository = stockItemRepository;
        this.catalogReadPort = catalogReadPort;
        this.currencyConversionPort = currencyConversionPort;
        this.entitlementFacade = entitlementFacade;
        this.purchaseHistoryPort = purchaseHistoryPort;
    }

    @Transactional(readOnly = true)
    public PartCostFiguresView getFigures(UUID partId) {
        if (catalogReadPort.getPartSummaries(List.of(partId)).isEmpty()) {
            throw new ResourceNotFoundException("Part not found: " + partId);
        }
        StockItemRepository.PartCostTotals totals = stockItemRepository.sumOwnedCostOfPart(partId);
        BigDecimal units = orZero(totals.getUnitsWithCost());
        return new PartCostFiguresView(
                currencyConversionPort.getTenantBaseCurrency(),
                units.signum() > 0 ? Money.unitPrice(totals.getValue(), units) : null,
                units,
                orZero(totals.getUnitsWithoutCost()),
                lastPurchase(partId)
        );
    }

    private LastPurchaseView lastPurchase(UUID partId) {
        if (!entitlementFacade.getEffectiveForCurrentTenant().isEnabled(Feature.PURCHASING)) {
            return null;
        }
        boolean showOrder = StockCostAccess.canViewOrders();
        return purchaseHistoryPort.flatMap(port -> port.findLastReceivedPurchase(partId))
                .map(p -> new LastPurchaseView(p.unitCost(), p.receivedOn(),
                        showOrder ? p.purchaseOrderId() : null, showOrder ? p.poReference() : null))
                .orElse(null);
    }

    private static BigDecimal orZero(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
