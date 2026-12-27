package com.ims.common.audit;

import com.ims.common.audit.snapshot.IdentitySnapshots.ApiTokenSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.DashboardBlueprintSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.OrganizationSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.ReferenceSequenceSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.RoleSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.SupportSessionSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.TenantSettingSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.UserSnapshot;

import java.util.Map;
import java.util.UUID;

public final class IdentityAuditEntry {

    private IdentityAuditEntry() {
    }

    public static AuditEntry loginSuccess(UserSnapshot user) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER_ACCESS, user.id(), user.email(),
                AuditAction.LOGIN, AuditOutcome.SUCCESS, null, null, null, null, user, Map.of()
        );
    }

    public static AuditEntry loginRejected(UUID userId, String email, String reason) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER_ACCESS, userId, email,
                AuditAction.LOGIN, AuditOutcome.REJECTED, reason, null, null, null, null, Map.of()
        );
    }

    public static AuditEntry logout(UUID userId, String email) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER_ACCESS, userId, email,
                AuditAction.LOGOUT, AuditOutcome.SUCCESS, null, null, null, null, null, Map.of()
        );
    }

    public static AuditEntry inviteUser(UserSnapshot invited) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER, invited.id(), invited.email(),
                AuditAction.INVITE_USER, AuditOutcome.SUCCESS, null, null, null, null, invited, Map.of()
        );
    }

    public static AuditEntry acceptInvite(UserSnapshot before, UserSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER, after.id(), after.email(),
                AuditAction.ACCEPT_INVITE, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry requestPasswordReset(UUID userId, String email) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER_ACCESS, userId, email,
                AuditAction.REQUEST_PASSWORD_RESET, AuditOutcome.SUCCESS, null, null, null, null, null, Map.of()
        );
    }

    public static AuditEntry resetPassword(UserSnapshot user) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER_ACCESS, user.id(), user.email(),
                AuditAction.RESET_PASSWORD, AuditOutcome.SUCCESS, null, null, null, null, user, Map.of()
        );
    }

    public static AuditEntry assignRoles(UserSnapshot before, UserSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER, after.id(), after.email(),
                AuditAction.ASSIGN_ROLES, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry createOrganization(OrganizationSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.ORGANIZATION, after.id(), after.slug(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry createAdminUser(UserSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.USER, after.id(), after.email(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editOrganization(OrganizationSnapshot before, OrganizationSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.ORGANIZATION, after.id(), after.slug(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry createRole(RoleSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.ROLE, after.id(), after.name(),
                AuditAction.CREATE, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry editRole(RoleSnapshot before, RoleSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.ROLE, after.id(), after.name(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry deleteRole(RoleSnapshot before) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.ROLE, before.id(), before.name(),
                AuditAction.DELETE, AuditOutcome.SUCCESS, null, null, null, before, null, Map.of()
        );
    }

    public static AuditEntry createApiToken(ApiTokenSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.API_TOKEN, after.id(),
                after.name() + " (" + after.tokenPrefix() + ")",
                AuditAction.CREATE_TOKEN, AuditOutcome.SUCCESS, null, null, null, null, after, Map.of()
        );
    }

    public static AuditEntry revokeApiToken(ApiTokenSnapshot before, ApiTokenSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.API_TOKEN, after.id(),
                after.name() + " (" + after.tokenPrefix() + ")",
                AuditAction.REVOKE_TOKEN, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry upsertSetting(TenantSettingSnapshot before, TenantSettingSnapshot after) {
        AuditAction action = before == null ? AuditAction.CREATE : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.TENANT_SETTING, after.id(), after.settingKey(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry updateReferenceSequence(ReferenceSequenceSnapshot before, ReferenceSequenceSnapshot after) {
        AuditAction action = before == null ? AuditAction.CREATE : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.REFERENCE_SEQUENCE, after.id(), after.sequenceKey(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry startSupportSession(SupportSessionSnapshot session) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.SUPPORT_SESSION, session.sessionId(),
                session.platformActorEmail() + " -> " + session.targetTenantSlug(),
                AuditAction.START_SUPPORT_SESSION, AuditOutcome.SUCCESS, session.reason(),
                session.sessionId().toString(), null, null, session, Map.of()
        );
    }

    public static AuditEntry saveDashboardBlueprint(DashboardBlueprintSnapshot before, DashboardBlueprintSnapshot after) {
        AuditAction action = before == null ? AuditAction.CREATE : AuditAction.EDIT;
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.DASHBOARD_BLUEPRINT, after.id(), after.title(),
                action, AuditOutcome.SUCCESS, null, null, null, before, after, Map.of()
        );
    }

    public static AuditEntry resetDashboardBlueprint(DashboardBlueprintSnapshot before, DashboardBlueprintSnapshot after) {
        return new AuditEntry(
                AuditCategory.IDENTITY_ACCESS, AuditEntityType.DASHBOARD_BLUEPRINT, after != null ? after.id() : before.id(),
                after != null ? after.title() : before.title(),
                AuditAction.EDIT, AuditOutcome.SUCCESS, "Reset dashboard blueprint", null, null, before, after, Map.of()
        );
    }
}
