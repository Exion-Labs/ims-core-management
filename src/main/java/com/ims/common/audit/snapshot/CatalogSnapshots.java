package com.ims.common.audit.snapshot;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public final class CatalogSnapshots {

    private CatalogSnapshots() {
    }

    public record PartSnapshot(
            UUID id,
            String ipn,
            String revision,
            String name,
            String description,
            UUID categoryId,
            String categoryName,
            String unit,
            BigDecimal minimumStock,
            boolean active,
            boolean assembly,
            boolean component,
            boolean trackable,
            boolean purchaseable,
            boolean salable,
            boolean virtual,
            UUID defaultLocationId,
            String customBarcode,
            String itemType,
            Integer serviceDurationMins,
            int serviceBufferMins
    ) {}

    public record PartCategorySnapshot(
            UUID id,
            String name,
            String description,
            UUID parentId,
            String pathString,
            boolean structural,
            UUID defaultLocationId,
            String defaultKeywords
    ) {}

    public record ParameterTemplateSnapshot(
            UUID id,
            String name,
            String units,
            String description,
            boolean checkbox,
            String choices,
            UUID categoryId
    ) {}

    public record PartParameterSnapshot(
            UUID id,
            UUID partId,
            String partIpn,
            UUID templateId,
            String templateName,
            String dataValue,
            BigDecimal numericValue
    ) {}

    public record BomSubstituteSnapshot(
            UUID id,
            UUID substitutePartId,
            String substitutePartIpn
    ) {}

    public record BomItemSnapshot(
            UUID id,
            UUID assemblyPartId,
            String assemblyIpn,
            UUID subPartId,
            String componentIpn,
            BigDecimal quantity,
            String reference,
            String note,
            boolean optional,
            boolean allowVariants,
            String overage,
            List<BomSubstituteSnapshot> substitutes
    ) {}
}
