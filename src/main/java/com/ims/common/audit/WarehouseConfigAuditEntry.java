package com.ims.common.audit;

import com.ims.common.audit.snapshot.WarehouseConfigSnapshots.PartTestTemplateSnapshot;
import com.ims.common.audit.snapshot.WarehouseConfigSnapshots.StockLocationSnapshot;

import java.util.Map;

public final class WarehouseConfigAuditEntry {

    private WarehouseConfigAuditEntry() {
    }

    public static AuditEntry createLocation(StockLocationSnapshot after) {
        return new AuditEntry(
                AuditCategory.WAREHOUSE_CONFIG, AuditEntityType.STOCK_LOCATION, after.id(), after.pathString(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editLocation(StockLocationSnapshot before, StockLocationSnapshot after) {
        return new AuditEntry(
                AuditCategory.WAREHOUSE_CONFIG, AuditEntityType.STOCK_LOCATION, after.id(), after.pathString(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry moveLocation(StockLocationSnapshot before, StockLocationSnapshot after) {
        return new AuditEntry(
                AuditCategory.WAREHOUSE_CONFIG, AuditEntityType.STOCK_LOCATION, after.id(), after.pathString(),
                AuditAction.MOVE, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteLocation(StockLocationSnapshot before, String mode) {
        return new AuditEntry(
                AuditCategory.WAREHOUSE_CONFIG, AuditEntityType.STOCK_LOCATION, before.id(), before.pathString(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null,
                mode != null ? Map.of("mode", mode) : Map.of()
        );
    }

    public static AuditEntry createTestTemplate(PartTestTemplateSnapshot after) {
        return new AuditEntry(
                AuditCategory.WAREHOUSE_CONFIG, AuditEntityType.PART_TEST_TEMPLATE, after.id(),
                after.partIpn() + " \u00b7 " + after.testName(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }
}
