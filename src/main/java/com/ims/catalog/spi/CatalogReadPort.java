package com.ims.catalog.spi;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Public read port for the Part Catalog & BOM bounded context.
 * Never exposes JPA @Entity instances outside com.ims.catalog.
 */
public interface CatalogReadPort {

    record PartSummary(
            UUID id,
            String ipn,
            String name,
            String description,
            String unit,
            String revision,
            boolean active,
            boolean assembly,
            boolean component,
            boolean trackable,
            boolean purchaseable,
            boolean salable,
            boolean virtual
    ) {
        /** Services are never stocked, purchased, allocated, or shipped. */
        public boolean isService() {
            return virtual;
        }

        public String itemType() {
            return virtual ? "SERVICE" : "GOODS";
        }
    }

    record BomItemSummary(
            UUID id,
            UUID subPartId,
            String subPartIpn,
            String subPartName,
            String subPartUnit,
            boolean subPartAssembly,
            BigDecimal quantity,
            boolean optional,
            boolean consumable,
            String reference
    ) {}

    record PartThreshold(
            UUID id,
            String ipn,
            String name,
            String unit,
            BigDecimal minimumStock,
            boolean active
    ) {}

    record PartQuickCatalogInfo(
            UUID id,
            String ipn,
            String name,
            String description,
            String categoryPathString,
            String revision,
            String unit,
            BigDecimal minimumStock,
            boolean active,
            boolean trackable,
            boolean purchaseable,
            boolean salable,
            BigDecimal catalogCostPrice,
            BigDecimal catalogSellingPrice
    ) {}

    /**
     * Booking details of a catalog item. {@code sellingPrice} is null when the catalog has no valid price.
     * {@code currency} is null when the price is in the tenant's base currency.
     */
    record ServiceBookingInfo(
            UUID id,
            String name,
            boolean service,
            boolean active,
            boolean salable,
            Integer durationMins,
            int bufferMins,
            BigDecimal sellingPrice,
            String currency
    ) {}

    /** Catalog prices. A price is null when the catalog has none, and the currency is null for the base currency. */
    record PartPrices(BigDecimal costPrice, BigDecimal sellingPrice, String currency) {}

    default Map<UUID, PartPrices> getPartPrices(Collection<UUID> partIds) {
        return Map.of();
    }

    Map<UUID, ServiceBookingInfo> getServiceBookingInfos(Collection<UUID> partIds);

    default Optional<PartQuickCatalogInfo> findPartQuickCatalogInfo(UUID partId) {
        return Optional.empty();
    }

    Optional<PartThreshold> findPartThreshold(UUID partId);

    PartSummary requirePartSummary(UUID partId);

    Optional<PartSummary> findPartSummary(UUID partId);

    Map<UUID, PartSummary> getPartSummaries(Collection<UUID> partIds);

    List<UUID> listVariantIds(UUID templatePartId);

    List<UUID> listAllPartIds();

    List<PartSummary> listPartSummariesPage(int page, int size);

    long countParts();

    List<PartSummary> searchPartsByKeyword(String query, int limit);

    Optional<PartSummary> findPartByIpn(String ipn, String revision);

    Optional<PartSummary> findFirstPartByIpn(String ipn);

    List<UUID> searchMatchingPartIds(String query, int limit);

    List<BomItemSummary> listBomItems(UUID assemblyPartId);
}
