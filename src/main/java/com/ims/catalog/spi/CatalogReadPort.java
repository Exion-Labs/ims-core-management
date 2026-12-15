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
    ) {}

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
