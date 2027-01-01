package com.ims.common.audit.snapshot;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class IdentitySnapshots {

    private IdentitySnapshots() {
    }

    public record UserSnapshot(
            UUID id,
            String email,
            String fullName,
            String status,
            List<String> roles
    ) {}

    public record OrganizationSnapshot(
            UUID id,
            String name,
            String slug,
            String status,
            String baseCurrency,
            String timezone,
            String logoUrl,
            String address,
            String phone,
            String billTerms,
            String billStyle
    ) {}

    public record RoleSnapshot(
            UUID id,
            String name,
            String description,
            boolean systemRole,
            List<String> permissions
    ) {}

    public record ApiTokenSnapshot(
            UUID id,
            String name,
            String tokenPrefix,
            List<String> scopes,
            Instant expiresAt,
            boolean revoked
    ) {}

    public record TenantSettingSnapshot(
            UUID id,
            String settingKey,
            String settingValue,
            String valueType
    ) {}

    public record ReferenceSequenceSnapshot(
            UUID id,
            String sequenceKey,
            String prefix,
            int padding,
            long nextValue
    ) {}

    public record SupportSessionSnapshot(
            UUID sessionId,
            UUID platformUserId,
            String platformActorEmail,
            UUID targetTenantId,
            String targetTenantSlug,
            Instant expiresAt,
            String reason
    ) {}

    public record DashboardBlueprintSnapshot(
            UUID id,
            UUID userId,
            String presetCode,
            String title,
            int widgetCount
    ) {}
}
