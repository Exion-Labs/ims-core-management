package com.ims.common.audit;

import com.ims.common.audit.snapshot.CatalogSnapshots.BomItemSnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.ParameterTemplateSnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.PartCategorySnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.PartParameterSnapshot;
import com.ims.common.audit.snapshot.CatalogSnapshots.PartSnapshot;

import java.math.BigDecimal;
import java.util.Map;

public final class CatalogAuditEntry {

    private CatalogAuditEntry() {
    }

    private static String partLabel(PartSnapshot p) {
        return p.ipn() + " (Rev " + p.revision() + ")";
    }

    public static AuditEntry createPart(PartSnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART, after.id(), partLabel(after),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editPart(PartSnapshot before, PartSnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART, after.id(), partLabel(after),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    /** Prices are not part of the snapshot, so the new cost price is recorded as a detail. */
    public static AuditEntry fillCostPrice(PartSnapshot part, BigDecimal costPrice) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART, part.id(), partLabel(part),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, part, part, Map.of("costPrice", costPrice)
        );
    }

    public static AuditEntry deletePart(PartSnapshot before) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART, before.id(), partLabel(before),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createCategory(PartCategorySnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART_CATEGORY, after.id(), after.pathString(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editCategory(PartCategorySnapshot before, PartCategorySnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART_CATEGORY, after.id(), after.pathString(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry moveCategory(PartCategorySnapshot before, PartCategorySnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART_CATEGORY, after.id(), after.pathString(),
                AuditAction.MOVE, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteCategory(PartCategorySnapshot before, String mode) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART_CATEGORY, before.id(), before.pathString(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null,
                mode != null ? Map.of("mode", mode) : Map.of()
        );
    }

    public static AuditEntry createParameterTemplate(ParameterTemplateSnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PARAMETER_TEMPLATE, after.id(), after.name(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry deleteParameterTemplate(ParameterTemplateSnapshot before) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PARAMETER_TEMPLATE, before.id(), before.name(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry upsertPartParameter(PartParameterSnapshot before, PartParameterSnapshot after) {
        AuditAction action = before == null ? AuditAction.CREATE : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART_PARAMETER, after.id(),
                after.partIpn() + " \u00b7 " + after.templateName(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deletePartParameter(PartParameterSnapshot before) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.PART_PARAMETER, before.id(),
                before.partIpn() + " \u00b7 " + before.templateName(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createBomItem(BomItemSnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.BOM_ITEM, after.id(),
                after.assemblyIpn() + " -> " + after.componentIpn(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editBomItem(BomItemSnapshot before, BomItemSnapshot after) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.BOM_ITEM, after.id(),
                after.assemblyIpn() + " -> " + after.componentIpn(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteBomItem(BomItemSnapshot before) {
        return new AuditEntry(
                AuditCategory.CATALOG_BOM, AuditEntityType.BOM_ITEM, before.id(),
                before.assemblyIpn() + " -> " + before.componentIpn(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }
}
