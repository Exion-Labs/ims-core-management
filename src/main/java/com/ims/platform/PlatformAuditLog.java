package com.ims.platform;

import com.ims.common.GlobalEntity;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.JsonChanges;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Immutable, insert-only platform control-plane audit log.
 * Has no public setters; instances are constructed exclusively by PlatformAuditRecorder.
 */
@Entity
@GlobalEntity
@Immutable
@Table(name = "platform_audit_log")
public class PlatformAuditLog {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id = UUID.randomUUID();

    @Column(name = "audit_seq", insertable = false, updatable = false)
    private Long auditSeq;

    @Column(name = "event_key", updatable = false, length = 180)
    private String eventKey;

    @Column(name = "actor_type", nullable = false, updatable = false, length = 32)
    private String actorType = "PLATFORM_OPERATOR";

    @Column(name = "platform_user_id", updatable = false)
    private UUID platformUserId;

    @Column(name = "actor_email", updatable = false, length = 255)
    private String actorEmail;

    @Column(nullable = false, updatable = false, length = 64)
    private String action;

    @Column(nullable = false, updatable = false, length = 24)
    private String outcome = "SUCCESS";

    @Column(name = "target_type", updatable = false, length = 64)
    private String targetType;

    @Column(name = "target_id", updatable = false)
    private UUID targetId;

    @Column(name = "target_label", updatable = false, length = 200)
    private String targetLabel;

    @Column(updatable = false, length = 500)
    private String reason;

    @Column(name = "request_id", updatable = false, length = 100)
    private String requestId;

    @Column(updatable = false, length = 64)
    private String ip;

    @Column(name = "user_agent", updatable = false, length = 500)
    private String userAgent;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "before_state", updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> beforeState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "after_state", updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> afterState;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    private List<JsonChanges.FieldDiff> changes = List.of();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    private Map<String, Object> details = Map.of();

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    protected PlatformAuditLog() {
    }

    static PlatformAuditLog create(
            PlatformAuditEntry entry,
            AuditContext.Snapshot ctx,
            Instant occurredAt,
            Map<String, Object> beforeState,
            Map<String, Object> afterState,
            List<JsonChanges.FieldDiff> changes
    ) {
        PlatformAuditLog log = new PlatformAuditLog();
        log.eventKey = entry.eventKey();
        log.actorType = entry.actorType();
        log.platformUserId = entry.platformUserId();
        log.actorEmail = entry.actorEmail();
        log.action = entry.action();
        log.outcome = entry.outcome();
        log.targetType = entry.targetType();
        log.targetId = entry.targetId();
        log.targetLabel = entry.targetLabel();
        log.reason = entry.reason();
        log.requestId = ctx.requestId();
        log.ip = ctx.ip();
        log.userAgent = ctx.userAgent();
        log.beforeState = beforeState;
        log.afterState = afterState;
        log.changes = changes != null ? changes : List.of();
        log.details = entry.details() != null ? entry.details() : Map.of();
        log.occurredAt = occurredAt;
        return log;
    }

    public UUID getId() { return id; }
    public Long getAuditSeq() { return auditSeq; }
    public String getEventKey() { return eventKey; }
    public String getActorType() { return actorType; }
    public UUID getPlatformUserId() { return platformUserId; }
    public String getActorEmail() { return actorEmail; }
    public String getAction() { return action; }
    public String getOutcome() { return outcome; }
    public String getTargetType() { return targetType; }
    public UUID getTargetId() { return targetId; }
    public String getTargetLabel() { return targetLabel; }
    public String getReason() { return reason; }
    public String getRequestId() { return requestId; }
    public String getIp() { return ip; }
    public String getUserAgent() { return userAgent; }
    public Map<String, Object> getBeforeState() { return beforeState; }
    public Map<String, Object> getAfterState() { return afterState; }
    public List<JsonChanges.FieldDiff> getChanges() { return changes; }
    public Map<String, Object> getDetails() { return details; }
    public Instant getOccurredAt() { return occurredAt; }
}
