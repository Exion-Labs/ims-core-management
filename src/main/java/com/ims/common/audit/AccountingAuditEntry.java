package com.ims.common.audit;

import java.util.Map;
import java.util.UUID;

public final class AccountingAuditEntry {

    private AccountingAuditEntry() {
    }

    public static AuditEntry action(
            AuditAction action, AuditEntityType entityType, UUID entityId, String label, String reason, Map<String, Object> details
    ) {
        return new AuditEntry(AuditCategory.FINANCE, entityType, entityId, label, action, AuditOutcome.SUCCESS, reason,
                null, null, null, null, details);
    }

    /** Records that a user reviewed an old entry and confirmed it without a change. */
    public static AuditEntry confirmedAsIs(
            AuditCategory category, AuditEntityType documentType, UUID documentId, String reference,
            String reason, String reviewType, UUID reviewedId
    ) {
        return new AuditEntry(
                category, documentType, documentId, reference,
                AuditAction.CONFIRM_AS_IS, AuditOutcome.SUCCESS, reason, null, null, null, null,
                Map.of("reviewType", reviewType, "reviewedId", reviewedId.toString())
        );
    }
}
