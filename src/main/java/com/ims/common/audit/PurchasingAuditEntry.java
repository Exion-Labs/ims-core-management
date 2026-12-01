package com.ims.common.audit;

import com.ims.common.audit.snapshot.PurchasingSnapshots.PurchaseOrderSnapshot;
import com.ims.common.audit.snapshot.PurchasingSnapshots.PurchaseReturnSnapshot;

import java.util.Map;

public final class PurchasingAuditEntry {

    private PurchasingAuditEntry() {
    }

    public static AuditEntry createPo(PurchaseOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.PURCHASING, AuditEntityType.PURCHASE_ORDER, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editPo(PurchaseOrderSnapshot before, PurchaseOrderSnapshot after) {
        return new AuditEntry(
                AuditCategory.PURCHASING, AuditEntityType.PURCHASE_ORDER, after.id(), after.reference(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry poAction(
            AuditAction action,
            PurchaseOrderSnapshot before,
            PurchaseOrderSnapshot after,
            String reason,
            String correlationId,
            Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.PURCHASING, AuditEntityType.PURCHASE_ORDER, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, reason, correlationId, null, before, after, details
        );
    }

    public static AuditEntry createRtv(PurchaseReturnSnapshot after) {
        return new AuditEntry(
                AuditCategory.PURCHASING, AuditEntityType.PURCHASE_RETURN_ORDER, after.id(), after.reference(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editRtv(PurchaseReturnSnapshot before, PurchaseReturnSnapshot after) {
        return new AuditEntry(
                AuditCategory.PURCHASING, AuditEntityType.PURCHASE_RETURN_ORDER, after.id(), after.reference(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry rtvAction(
            AuditAction action,
            PurchaseReturnSnapshot before,
            PurchaseReturnSnapshot after,
            String reason,
            Map<String, Object> details
    ) {
        return new AuditEntry(
                AuditCategory.PURCHASING, AuditEntityType.PURCHASE_RETURN_ORDER, after.id(), after.reference(),
                action, AuditOutcome.SUCCESS, reason, after.reference(), null, before, after, details
        );
    }
}
