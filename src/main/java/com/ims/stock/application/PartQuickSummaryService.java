package com.ims.stock.application;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.partner.spi.CurrencyConversionPort;
import com.ims.partner.spi.PartnerReadPort;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.stock.domain.model.StockLocation;
import com.ims.stock.infrastructure.persistence.StockItemRepository;
import com.ims.stock.infrastructure.persistence.StockLocationRepository;
import com.ims.stock.spi.PartPurchaseHistoryPort;
import com.ims.stock.spi.StockReadPort;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class PartQuickSummaryService {

    public record QuickLocationBalanceView(
            UUID locationId,
            String locationName,
            String locationPathString,
            BigDecimal quantity,
            long lotCount
    ) {}

    public record QuickPriceBreakView(
            UUID id,
            BigDecimal minQuantity,
            BigDecimal unitPrice,
            BigDecimal internalUnitPrice,
            String currency
    ) {}

    public record QuickSupplierPartSummaryView(
            UUID supplierPartId,
            UUID supplierId,
            String supplierName,
            String sku,
            BigDecimal packQuantity,
            BigDecimal moq,
            BigDecimal multiple,
            Integer leadTimeDays,
            String currency,
            BigDecimal resolvedAutoPackPrice,
            BigDecimal resolvedAutoInternalUnitPrice,
            String autoPriceSource,
            BigDecimal matchedMinQuantity,
            List<QuickPriceBreakView> priceBreaks
    ) {}

    public record QuickPurchaseHistoryItemView(
            UUID purchaseOrderId,
            String poReference,
            String poStatus,
            LocalDate orderDate,
            UUID supplierId,
            String supplierName,
            String supplierSku,
            boolean sameSupplier,
            BigDecimal orderedPacks,
            BigDecimal packQuantity,
            BigDecimal unitPrice,
            BigDecimal discountPercent,
            BigDecimal netPackPrice,
            BigDecimal internalUnitCost,
            String currency
    ) {}

    public record QuickStockLotSummaryView(
            UUID stockItemId,
            String locationPathString,
            BigDecimal quantity,
            String serialNumber,
            String batchCode,
            String status,
            LocalDate expiryDate,
            BigDecimal purchasePrice,
            String currency,
            String packaging
    ) {}

    public record PartQuickSummaryView(
            UUID partId,
            String ipn,
            String name,
            String description,
            String categoryPathString,
            String revision,
            String unit,
            BigDecimal minimumStock,
            boolean trackable,
            boolean purchaseable,
            boolean salable,
            String currency,
            BigDecimal catalogCostPrice,
            BigDecimal catalogSellingPrice,
            boolean lowStock,
            StockService.StockSummaryView stock,
            List<QuickLocationBalanceView> topLocations,
            QuickStockLotSummaryView selectedLot,
            QuickSupplierPartSummaryView selectedSupplierPart,
            List<QuickSupplierPartSummaryView> otherSupplierParts,
            List<QuickPurchaseHistoryItemView> recentPurchases
    ) {}

    private final CatalogReadPort catalogReadPort;
    private final PartnerReadPort partnerReadPort;
    private final CurrencyConversionPort currencyConversionPort;
    private final StockService stockService;
    private final StockLocationRepository locationRepository;
    private final StockItemRepository stockItemRepository;
    private final EntitlementFacade entitlementFacade;
    private final Optional<PartPurchaseHistoryPort> purchaseHistoryPort;

    public PartQuickSummaryService(
            CatalogReadPort catalogReadPort,
            PartnerReadPort partnerReadPort,
            CurrencyConversionPort currencyConversionPort,
            StockService stockService,
            StockLocationRepository locationRepository,
            StockItemRepository stockItemRepository,
            EntitlementFacade entitlementFacade,
            Optional<PartPurchaseHistoryPort> purchaseHistoryPort
    ) {
        this.catalogReadPort = catalogReadPort;
        this.partnerReadPort = partnerReadPort;
        this.currencyConversionPort = currencyConversionPort;
        this.stockService = stockService;
        this.locationRepository = locationRepository;
        this.stockItemRepository = stockItemRepository;
        this.entitlementFacade = entitlementFacade;
        this.purchaseHistoryPort = purchaseHistoryPort;
    }

    @Transactional(readOnly = true)
    public PartQuickSummaryView getQuickSummary(
            UUID partId,
            UUID supplierPartId,
            UUID supplierId,
            UUID stockItemId,
            BigDecimal quantity
    ) {
        CatalogReadPort.PartQuickCatalogInfo part = catalogReadPort.findPartQuickCatalogInfo(partId)
                .orElseThrow(() -> new ResourceNotFoundException("Part not found: " + partId));

        Set<String> authorities = currentAuthorities();
        boolean canViewStock = authorities.contains("STOCK:VIEW");
        boolean canViewSuppliers = authorities.contains("COMPANY:VIEW") || authorities.contains("ORDER:VIEW");
        boolean canViewCost = authorities.contains("PART:UPDATE") || canViewSuppliers;
        boolean canViewLotCost = StockCostAccess.canView();
        boolean canViewPurchasing = authorities.contains("ORDER:VIEW")
                && entitlementFacade.getEffectiveForCurrentTenant().isEnabled(Feature.PURCHASING);

        String baseCurrency = currencyConversionPort.getTenantBaseCurrency();
        BigDecimal effectiveQty = (quantity != null && quantity.compareTo(BigDecimal.ZERO) > 0)
                ? quantity
                : BigDecimal.ONE;

        // 1. Stock totals, top warehouse bins, and optional selected lot
        StockService.StockSummaryView stockView = null;
        List<QuickLocationBalanceView> topLocations = List.of();
        QuickStockLotSummaryView selectedLot = null;
        boolean lowStock = false;

        if (canViewStock) {
            stockView = stockService.getPartStockSummary(partId);
            BigDecimal minStock = part.minimumStock() != null ? part.minimumStock() : BigDecimal.ZERO;
            lowStock = minStock.compareTo(BigDecimal.ZERO) > 0
                    && stockView.availableStock().compareTo(minStock) < 0;

            List<Object[]> rows = stockItemRepository.aggregateWarehouseLocationsByPartId(partId, PageRequest.of(0, 8));
            if (!rows.isEmpty()) {
                List<UUID> locIds = rows.stream().map(r -> (UUID) r[0]).toList();
                Map<UUID, StockLocation> locsById = new HashMap<>();
                for (StockLocation loc : locationRepository.findAllById(locIds)) {
                    locsById.put(loc.getId(), loc);
                }
                topLocations = new ArrayList<>(rows.size());
                for (Object[] r : rows) {
                    UUID locId = (UUID) r[0];
                    BigDecimal qtySum = (BigDecimal) r[1];
                    long lotCount = ((Number) r[2]).longValue();
                    StockLocation loc = locsById.get(locId);
                    topLocations.add(new QuickLocationBalanceView(
                            locId,
                            loc != null ? loc.getName() : "Unknown",
                            loc != null ? loc.getPathString() : "Unknown",
                            qtySum,
                            lotCount
                    ));
                }
            }

            if (stockItemId != null) {
                StockService.StockItemView item = stockService.getStockItem(stockItemId);
                if (item.partId().equals(partId)) {
                    selectedLot = new QuickStockLotSummaryView(
                            item.id(),
                            item.locationPathString(),
                            item.quantity(),
                            item.serialNumber(),
                            item.batchCode(),
                            item.status(),
                            item.expiryDate(),
                            canViewLotCost ? item.purchasePrice() : null,
                            canViewLotCost ? item.currency() : null,
                            item.packaging()
                    );
                }
            }
        }

        // 2. Supplier pack math & "Auto" price resolution
        QuickSupplierPartSummaryView selectedSupplierPart = null;
        List<QuickSupplierPartSummaryView> otherSupplierParts = List.of();

        if (canViewSuppliers) {
            List<PartnerReadPort.SupplierPartDetailSummary> allSp = partnerReadPort.listSupplierPartDetailsForPart(partId);
            List<QuickSupplierPartSummaryView> mapped = allSp.stream()
                    .map(sp -> toQuickSupplierPart(sp, effectiveQty, baseCurrency))
                    .toList();

            if (supplierPartId != null) {
                selectedSupplierPart = mapped.stream()
                        .filter(sp -> sp.supplierPartId().equals(supplierPartId))
                        .findFirst()
                        .orElse(null);
                otherSupplierParts = mapped.stream()
                        .filter(sp -> !sp.supplierPartId().equals(supplierPartId))
                        .toList();
            } else if (supplierId != null) {
                selectedSupplierPart = mapped.stream()
                        .filter(sp -> sp.supplierId().equals(supplierId))
                        .findFirst()
                        .orElse(null);
                UUID selectedId = selectedSupplierPart != null ? selectedSupplierPart.supplierPartId() : null;
                otherSupplierParts = mapped.stream()
                        .filter(sp -> !sp.supplierPartId().equals(selectedId))
                        .toList();
            } else {
                otherSupplierParts = mapped;
            }
        }

        // 3. Recent Purchase History
        List<QuickPurchaseHistoryItemView> recentPurchases = List.of();
        if (canViewPurchasing && purchaseHistoryPort.isPresent()) {
            UUID targetSupplierId = supplierId != null
                    ? supplierId
                    : (selectedSupplierPart != null ? selectedSupplierPart.supplierId() : null);

            recentPurchases = purchaseHistoryPort.get().findRecentPurchasesForPart(partId, 5).stream()
                    .map(rec -> new QuickPurchaseHistoryItemView(
                            rec.purchaseOrderId(),
                            rec.poReference(),
                            rec.poStatus(),
                            rec.orderDate(),
                            rec.supplierId(),
                            rec.supplierName(),
                            rec.supplierSku(),
                            targetSupplierId != null && targetSupplierId.equals(rec.supplierId()),
                            rec.orderedPacks(),
                            rec.packQuantity(),
                            rec.unitPrice(),
                            rec.discountPercent(),
                            rec.netPackPrice(),
                            rec.internalUnitCost(),
                            rec.currency()
                    ))
                    .toList();
        }

        return new PartQuickSummaryView(
                part.id(),
                part.ipn(),
                part.name(),
                part.description(),
                part.categoryPathString(),
                part.revision(),
                part.unit(),
                part.minimumStock(),
                part.trackable(),
                part.purchaseable(),
                part.salable(),
                baseCurrency,
                canViewCost ? part.catalogCostPrice() : null,
                part.catalogSellingPrice(),
                lowStock,
                stockView,
                topLocations,
                selectedLot,
                selectedSupplierPart,
                otherSupplierParts,
                recentPurchases
        );
    }

    private QuickSupplierPartSummaryView toQuickSupplierPart(
            PartnerReadPort.SupplierPartDetailSummary sp,
            BigDecimal qty,
            String baseCurrency
    ) {
        BigDecimal packQty = sp.packQuantity() != null && sp.packQuantity().compareTo(BigDecimal.ZERO) > 0
                ? sp.packQuantity()
                : BigDecimal.ONE;
        String spCurrency = sp.currency() != null ? sp.currency() : baseCurrency;

        List<PartnerReadPort.SupplierPriceBreakSummary> breaks = sp.priceBreaks() != null
                ? sp.priceBreaks()
                : List.of();

        List<QuickPriceBreakView> breakViews = breaks.stream()
                .sorted(Comparator.comparing(PartnerReadPort.SupplierPriceBreakSummary::minQuantity))
                .map(pb -> {
                    BigDecimal packPrice = currencyConversionPort.convert(pb.unitPrice(), pb.currency(), baseCurrency);
                    BigDecimal unitCost = packPrice.divide(packQty, 6, RoundingMode.HALF_UP);
                    return new QuickPriceBreakView(pb.id(), pb.minQuantity(), packPrice, unitCost, baseCurrency);
                })
                .toList();

        // Mirrors PurchaseOrderService.addLineItem -> partnerReadPort.resolveBestPriceBreak
        Optional<PartnerReadPort.SupplierPriceBreakSummary> bestBreak = breaks.stream()
                .filter(pb -> pb.minQuantity().compareTo(qty) <= 0)
                .max(Comparator.comparing(PartnerReadPort.SupplierPriceBreakSummary::minQuantity))
                .or(() -> breaks.stream().min(Comparator.comparing(PartnerReadPort.SupplierPriceBreakSummary::minQuantity)));

        BigDecimal resolvedAutoPackPrice;
        String source;
        BigDecimal matchedMinQty = null;

        if (bestBreak.isPresent()) {
            PartnerReadPort.SupplierPriceBreakSummary pb = bestBreak.get();
            resolvedAutoPackPrice = currencyConversionPort.convert(pb.unitPrice(), pb.currency(), baseCurrency);
            source = "PRICE_BREAK";
            matchedMinQty = pb.minQuantity();
        } else {
            resolvedAutoPackPrice = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            source = "NO_PRICE_BREAK_DEFAULTS_ZERO";
        }

        BigDecimal resolvedInternalUnitPrice = resolvedAutoPackPrice.divide(packQty, 6, RoundingMode.HALF_UP);

        return new QuickSupplierPartSummaryView(
                sp.id(),
                sp.supplierId(),
                sp.supplierName(),
                sp.sku(),
                packQty,
                sp.moq(),
                sp.multiple(),
                sp.leadTimeDays(),
                spCurrency,
                resolvedAutoPackPrice,
                resolvedInternalUnitPrice,
                source,
                matchedMinQty,
                breakViews
        );
    }

    private static Set<String> currentAuthorities() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || auth.getAuthorities() == null) {
            return Set.of();
        }
        return auth.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());
    }
}
