package com.ims.common.audit;

import com.ims.common.BaseTenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable, insert-only tenant audit trail entry.
 * Has no public setters; instances are constructed exclusively by AuditRecorder.
 */
@Entity
@Immutable
@Table(name = "audit_event")
public class AuditEvent extends BaseTenantEntity {

    @Column(name = "audit_seq", insertable = false, updatable = false)
    private Long auditSeq;

    @Column(name = "event_key", updatable = false, length = 180)
    private String eventKey;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "category", nullable = false, updatable = false, length = 48)
    private String category;

    @Column(name = "actor_type", nullable = false, updatable = false, length = 32)
    private String actorType;

    @Column(name = "actor_id", updatable = false)
    private UUID actorId;

    @Column(name = "actor_name", updatable = false, length = 200)
    private String actorName;

    @Column(name = "support_session_id", updatable = false)
    private UUID supportSessionId;

    @Column(name = "request_id", updatable = false, length = 100)
    private String requestId;

    @Column(name = "ip", updatable = false, length = 64)
    private String ip;

    @Column(name = "user_agent", updatable = false, length = 500)
    private String userAgent;

    @Column(name = "source", nullable = false, updatable = false, length = 32)
    private String source;

    @Column(name = "correlation_id", updatable = false, length = 100)
    private String correlationId;

    @Column(name = "entity_type", nullable = false, updatable = false, length = 80)
    private String entityType;

    @Column(name = "entity_id", updatable = false)
    private UUID entityId;

    @Column(name = "entity_label", updatable = false, length = 200)
    private String entityLabel;

    @Column(name = "action", nullable = false, updatable = false, length = 64)
    private String action;

    @Column(name = "outcome", nullable = false, updatable = false, length = 24)
    private String outcome;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_state", updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> beforeState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_state", updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> afterState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "changes", nullable = false, updatable = false, columnDefinition = "jsonb")
    private List<JsonChanges.FieldDiff> changes = List.of();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details", nullable = false, updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> details = Map.of();

    @Column(name = "reason", updatable = false, length = 500)
    private String reason;

    protected AuditEvent() {
    }

    static AuditEvent create(
            AuditEntry entry,
            AuditContext.Snapshot ctx,
            Instant occurredAt,
            Map<String, Object> beforeState,
            Map<String, Object> afterState,
            List<JsonChanges.FieldDiff> changes
    ) {
        AuditEvent event = new AuditEvent();
        event.eventKey = entry.eventKey();
        event.occurredAt = occurredAt;
        event.category = entry.category().name();
        event.actorType = ctx.actorType().name();
        event.actorId = ctx.actorId();
        event.actorName = ctx.actorName();
        event.supportSessionId = ctx.supportSessionId();
        event.requestId = ctx.requestId();
        event.ip = ctx.ip();
        event.userAgent = ctx.userAgent();
        event.source = ctx.source() != null ? ctx.source().name() : AuditSource.WEB_UI.name();
        event.correlationId = entry.correlationId() != null ? entry.correlationId() : ctx.correlationId();
        event.entityType = entry.entityType().name();
        event.entityId = entry.entityId();
        event.entityLabel = entry.entityLabel();
        event.action = entry.action().name();
        event.outcome = entry.outcome().name();
        event.beforeState = beforeState;
        event.afterState = afterState;
        event.changes = changes != null ? changes : List.of();
        event.details = entry.details() != null ? entry.details() : Map.of();
        event.reason = entry.reason();
        return event;
    }

    public Long getAuditSeq() {
        return auditSeq;
    }

    public String getEventKey() {
        return eventKey;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getCategory() {
        return category;
    }

    public String getActorType() {
        return actorType;
    }

    public UUID getActorId() {
        return actorId;
    }

    public String getActorName() {
        return actorName;
    }

    public UUID getSupportSessionId() {
        return supportSessionId;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getIp() {
        return ip;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public String getSource() {
        return source;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getEntityType() {
        return entityType;
    }

    public UUID getEntityId() {
        return entityId;
    }

    public String getEntityLabel() {
        return entityLabel;
    }

    public String getAction() {
        return action;
    }

    public String getOutcome() {
        return outcome;
    }

    public Map<String, Object> getBeforeState() {
        return beforeState;
    }

    public Map<String, Object> getAfterState() {
        return afterState;
    }

    public List<JsonChanges.FieldDiff> getChanges() {
        return changes;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public String getReason() {
        return reason;
    }
}
