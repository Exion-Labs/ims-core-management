package com.ims.common.audit;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable audit intent carrier.
 * Package-private constructor ensures entries can only be created by closed domain builders
 * in com.ims.common.audit.
 */
public final class AuditEntry {

    private final AuditCategory category;
    private final AuditEntityType entityType;
    private final UUID entityId;
    private final String entityLabel;
    private final AuditAction action;
    private final AuditOutcome outcome;
    private final String reason;
    private final String correlationId;
    private final String eventKey;
    private final Object before;
    private final Object after;
    private final Map<String, Object> details;

    AuditEntry(
            AuditCategory category,
            AuditEntityType entityType,
            UUID entityId,
            String entityLabel,
            AuditAction action,
            AuditOutcome outcome,
            String reason,
            String correlationId,
            String eventKey,
            Object before,
            Object after,
            Map<String, Object> details
    ) {
        this.category = Objects.requireNonNull(category, "category must not be null");
        this.entityType = Objects.requireNonNull(entityType, "entityType must not be null");
        this.entityId = entityId;
        this.entityLabel = truncate(entityLabel, 200);
        this.action = Objects.requireNonNull(action, "action must not be null");
        this.outcome = outcome != null ? outcome : AuditOutcome.SUCCESS;
        this.reason = truncate(reason, 500);
        this.correlationId = truncate(correlationId, 100);
        this.eventKey = truncate(eventKey, 180);
        this.before = before;
        this.after = after;
        this.details = details == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public AuditCategory category() {
        return category;
    }

    public AuditEntityType entityType() {
        return entityType;
    }

    public UUID entityId() {
        return entityId;
    }

    public String entityLabel() {
        return entityLabel;
    }

    public AuditAction action() {
        return action;
    }

    public AuditOutcome outcome() {
        return outcome;
    }

    public String reason() {
        return reason;
    }

    public String correlationId() {
        return correlationId;
    }

    public String eventKey() {
        return eventKey;
    }

    public Object before() {
        return before;
    }

    public Object after() {
        return after;
    }

    public Map<String, Object> details() {
        return details;
    }

    private static String truncate(String val, int max) {
        if (val == null) {
            return null;
        }
        String trimmed = val.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }
}
