package com.ims.platform;

import com.ims.config.security.JwtTokenService;

import java.util.Map;
import java.util.UUID;

/**
 * Closed platform audit entry carrier with package-private constructor.
 */
public final class PlatformAuditEntry {

    private final String actorType;
    private final UUID platformUserId;
    private final String actorEmail;
    private final String action;
    private final String outcome;
    private final String targetType;
    private final UUID targetId;
    private final String targetLabel;
    private final String reason;
    private final String eventKey;
    private final Object before;
    private final Object after;
    private final Map<String, Object> details;

    PlatformAuditEntry(
            String actorType,
            UUID platformUserId,
            String actorEmail,
            String action,
            String outcome,
            String targetType,
            UUID targetId,
            String targetLabel,
            String reason,
            String eventKey,
            Object before,
            Object after,
            Map<String, Object> details
    ) {
        this.actorType = actorType != null ? actorType : "PLATFORM_OPERATOR";
        this.platformUserId = platformUserId;
        this.actorEmail = actorEmail != null ? actorEmail : "SYSTEM";
        this.action = action;
        this.outcome = outcome != null ? outcome : "SUCCESS";
        this.targetType = targetType;
        this.targetId = targetId;
        this.targetLabel = truncate(targetLabel, 200);
        this.reason = truncate(reason, 500);
        this.eventKey = truncate(eventKey, 180);
        this.before = before;
        this.after = after;
        this.details = details != null ? details : Map.of();
    }

    public String actorType() { return actorType; }
    public UUID platformUserId() { return platformUserId; }
    public String actorEmail() { return actorEmail; }
    public String action() { return action; }
    public String outcome() { return outcome; }
    public String targetType() { return targetType; }
    public UUID targetId() { return targetId; }
    public String targetLabel() { return targetLabel; }
    public String reason() { return reason; }
    public String eventKey() { return eventKey; }
    public Object before() { return before; }
    public Object after() { return after; }
    public Map<String, Object> details() { return details; }

    public static PlatformAuditEntry operatorLoginSuccess(UUID userId, String email, String role) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", userId, email, "PLATFORM_LOGIN", "SUCCESS",
                "PlatformUser", userId, email, null, null, null, Map.of("role", role), Map.of()
        );
    }

    public static PlatformAuditEntry operatorLoginRejected(UUID userId, String email, String reason) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", userId, email, "PLATFORM_LOGIN", "REJECTED",
                "PlatformUser", userId, email, reason, null, null, null, Map.of()
        );
    }

    public static PlatformAuditEntry unknownTenantLogin(String attemptedEmail) {
        return new PlatformAuditEntry(
                "ANONYMOUS", null, attemptedEmail, "TENANT_LOGIN_UNKNOWN_USER", "REJECTED",
                "TENANT_AUTH", null, attemptedEmail, "UNKNOWN_EMAIL", null, null, null, Map.of()
        );
    }

    static PlatformAuditEntry maintenance(
            JwtTokenService.PlatformUserPrincipal actor, String action, UUID windowId, Map<String, Object> details) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor.userId(), actor.email(), action, "SUCCESS",
                "MaintenanceWindow", windowId, "Maintenance window", null, null, null, null, details
        );
    }

    public static PlatformAuditEntry tenantCreated(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String slug, String adminEmail) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "TENANT_CREATED", "SUCCESS", "Tenant", tenantId, slug, null, null,
                null, Map.of("slug", slug, "adminEmail", adminEmail), Map.of()
        );
    }

    public static PlatformAuditEntry tenantStatusChanged(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String slug, String fromStatus, String toStatus) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "TENANT_STATUS_CHANGE", "SUCCESS", "Tenant", tenantId, slug, null, null,
                Map.of("status", fromStatus), Map.of("status", toStatus), Map.of()
        );
    }

    public static PlatformAuditEntry tenantPlanChanged(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String slug, String planCode) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "TENANT_PLAN_CHANGE", "SUCCESS", "Tenant", tenantId, slug, null, null,
                null, Map.of("planCode", planCode), Map.of()
        );
    }

    public static PlatformAuditEntry featureOverrideSet(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String slug, String featureKey, Boolean enabled, Long limitValue, String reason) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "TENANT_FEATURE_OVERRIDE", "SUCCESS", "Tenant", tenantId, slug, reason, null,
                null, Map.of("featureKey", featureKey, "enabled", String.valueOf(enabled), "limitValue", String.valueOf(limitValue)), Map.of()
        );
    }

    public static PlatformAuditEntry planFeatureUpdated(JwtTokenService.PlatformUserPrincipal actor, UUID planId, String planCode, String featureKey, boolean enabled, Long limitValue) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "PLAN_FEATURE_UPDATE", "SUCCESS", "Plan", planId, planCode, null, null,
                null, Map.of("featureKey", featureKey, "enabled", enabled, "limitValue", String.valueOf(limitValue)), Map.of()
        );
    }

    public static PlatformAuditEntry usageSnapshotCaptured(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String slug, long partsCount, long locationsCount) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "USAGE_SNAPSHOT_CAPTURED", "SUCCESS", "Tenant", tenantId, slug, null, null,
                null, null, Map.of("parts", partsCount, "locations", locationsCount)
        );
    }

    public static PlatformAuditEntry supportSessionStarted(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String slug, UUID sessionId, String reason) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "SUPPORT_SESSION_START", "SUCCESS", "Tenant", tenantId, slug, reason, null,
                null, null, Map.of("sessionId", sessionId.toString())
        );
    }

    public static PlatformAuditEntry outboxRetried(JwtTokenService.PlatformUserPrincipal actor, UUID eventId, String eventType) {
        return new PlatformAuditEntry(
                "PLATFORM_OPERATOR", actor != null ? actor.userId() : null, actor != null ? actor.email() : "SYSTEM",
                "OUTBOX_RETRY", "SUCCESS", "OutboxEvent", eventId, eventType, null, null,
                null, null, Map.of("eventType", eventType)
        );
    }

    private static String truncate(String val, int max) {
        if (val == null) return null;
        String t = val.trim();
        if (t.isEmpty()) return null;
        return t.length() <= max ? t : t.substring(0, max);
    }
}
