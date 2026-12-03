package com.ims.common.audit;

import com.ims.common.audit.snapshot.ManufacturingSnapshots.BuildOrderSnapshot;

import java.util.Map;

public final class ManufacturingAuditEntry {

    private ManufacturingAuditEntry() {
    }

    public static AuditEntry createBuild(BuildOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.MANUFACTURING, AuditEntityType.BUILD_ORDER, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry buildAction(
            AuditAction action,
            BuildOrderSnapshot before,
            BuildOrderSnapshot after,
            Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.MANUFACTURING, AuditEntityType.BUILD_ORDER, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, details
        );
    }
}
