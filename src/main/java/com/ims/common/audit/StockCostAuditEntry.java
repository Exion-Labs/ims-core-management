package com.ims.common.audit;

import com.ims.common.audit.snapshot.StockCostSnapshots.StockCostSnapshot;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Records every change to the unit cost of an existing stock lot. */
public final class StockCostAuditEntry {

    private StockCostAuditEntry() {
    }

    public static AuditEntry correctCost(StockCostSnapshot before, StockCostSnapshot after, String reason) {
        return entry(AuditAction.CORRECT_COST, before, after, reason, Map.of());
    }

    public static AuditEntry writeDown(StockCostSnapshot before, StockCostSnapshot after, String reason) {
        return entry(AuditAction.WRITE_DOWN, before, after, reason, Map.of());
    }

    public static AuditEntry mergeCost(StockCostSnapshot before, StockCostSnapshot after, List<UUID> mergedItemIds) {
        return entry(AuditAction.MERGE_COST, before, after, null,
                Map.of("mergedStockItemIds", mergedItemIds.stream().map(UUID::toString).toList()));
    }

    public static AuditEntry addedUnits(
            StockCostSnapshot before, StockCostSnapshot after, BigDecimal addedQuantity, BigDecimal addedUnitCost
    ) {
        return entry(AuditAction.ADD_UNITS_COST, before, after, null,
                Map.of("addedQuantity", addedQuantity, "addedUnitCost", addedUnitCost));
    }

    private static AuditEntry entry(
            AuditAction action, StockCostSnapshot before, StockCostSnapshot after, String reason, Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.STOCK_VALUE, AuditEntityType.STOCK_ITEM, after.id(), label(after),
                action, AuditOutcome.SUCCESS, reason, null, null, before, after, details
        );
    }

    private static String label(StockCostSnapshot s) {
        String lot = s.serialNumber() != null ? s.serialNumber() : s.batchCode();
        return lot != null ? s.partIpn() + " \u00b7 " + lot : s.partIpn();
    }
}
