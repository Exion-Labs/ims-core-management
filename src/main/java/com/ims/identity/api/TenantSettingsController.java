package com.ims.identity.api;

import com.ims.shared.PaginationUtils;
import com.ims.common.audit.AuditTrailQueryService;
import com.ims.common.idempotency.IdempotencyExempt;
import com.ims.common.sequence.ReferenceSequence;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.identity.application.TenantManagementService;
import com.ims.identity.domain.model.ApiToken;
import com.ims.identity.domain.model.Role;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.TenantSetting;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class TenantSettingsController {

    public record OrgProfileUpdateDto(
            @Size(max = 200) String name,
            @Size(min = 3, max = 3) String baseCurrency,
            @Size(max = 64) String timezone,
            @Size(max = 500) String logoUrl,
            @Size(max = 32) String businessVertical,
            Boolean applyDashboardPreset,
            @Size(max = 500) String address,
            @Size(max = 80) String phone,
            @Size(max = 2000) String billTerms,
            @Size(max = 32) String billStyle
    ) {}
    public record UserInviteDto(@NotBlank @Email @Size(max = 255) String email, @NotBlank @Size(max = 200) String fullName, List<UUID> roleIds) {}
    public record UserRoleUpdateDto(@NotNull List<UUID> roleIds) {}
    public record RoleUpsertDto(@NotBlank @Size(max = 100) String name, @Size(max = 300) String description, @NotNull List<String> permissions) {}
    public record ApiTokenCreateDto(@NotBlank @Size(max = 150) String name, List<String> scopes, Instant expiresAt) {}
    public record SettingUpsertDto(@NotBlank @Size(max = 120) String settingKey, @NotNull String settingValue, @Size(max = 32) String valueType) {}
    public record SequenceUpdateDto(@NotBlank @Size(max = 20) String prefix, @Min(1) @Max(12) int padding, @Min(1) long nextValue) {}

    private final TenantManagementService managementService;
    private final AuditTrailQueryService auditTrailQueryService;

    public TenantSettingsController(
            TenantManagementService managementService,
            AuditTrailQueryService auditTrailQueryService
    ) {
        this.managementService = managementService;
        this.auditTrailQueryService = auditTrailQueryService;
    }

    @GetMapping("/me")
    public TenantManagementService.MeResponse getMe(@AuthenticationPrincipal TenantUserPrincipal principal) {
        return managementService.getMe(principal);
    }

    @PatchMapping("/settings/organization")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public Tenant updateOrg(@Valid @RequestBody OrgProfileUpdateDto dto) {
        return managementService.updateOrganization(
                dto.name(),
                dto.baseCurrency(),
                dto.timezone(),
                dto.logoUrl(),
                dto.businessVertical(),
                Boolean.TRUE.equals(dto.applyDashboardPreset()),
                new TenantManagementService.BillDetails(dto.address(), dto.phone(), dto.billTerms(), dto.billStyle())
        );
    }

    @GetMapping("/settings/users")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    public Page<TenantManagementService.UserWithRolesView> listUsers(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return managementService.listUsers(q, PaginationUtils.pageable(page, size, 100, org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.ASC, "createdAt")));
    }

    @PostMapping("/settings/users/invite")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ADMIN:CREATE')")
    public TenantManagementService.InviteUserResult inviteUser(@Valid @RequestBody UserInviteDto dto) {
        return managementService.inviteUser(new TenantManagementService.InviteUserCommand(
                dto.email(), dto.fullName(), dto.roleIds()
        ));
    }

    @PostMapping("/settings/users/{userId}/resend-invite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ADMIN:CREATE')")
    public void resendInvite(@PathVariable UUID userId) {
        managementService.resendInvite(userId);
    }

    @PutMapping("/settings/users/{userId}/roles")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public TenantManagementService.UserWithRolesView updateUserRoles(
            @AuthenticationPrincipal TenantUserPrincipal principal,
            @PathVariable UUID userId,
            @Valid @RequestBody UserRoleUpdateDto dto
    ) {
        return managementService.updateUserRoles(principal.userId(), userId, dto.roleIds());
    }

    @GetMapping("/settings/roles")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    public List<Role> listRoles() {
        return managementService.listRoles();
    }

    @GetMapping("/settings/permissions")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    public List<String> availablePermissions() {
        return managementService.getAvailablePermissionsForTenant();
    }

    @PostMapping("/settings/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ADMIN:CREATE')")
    public Role createRole(@Valid @RequestBody RoleUpsertDto dto) {
        return managementService.createRole(dto.name(), dto.description(), dto.permissions());
    }

    @PutMapping("/settings/roles/{roleId}")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public Role updateRole(@PathVariable UUID roleId, @Valid @RequestBody RoleUpsertDto dto) {
        return managementService.updateRole(roleId, dto.name(), dto.description(), dto.permissions());
    }

    @DeleteMapping("/settings/roles/{roleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ADMIN:DELETE')")
    public void deleteRole(@PathVariable UUID roleId) {
        managementService.deleteRole(roleId);
    }

    @GetMapping("/settings/api-tokens")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    @RequiresFeature(Feature.API_ACCESS)
    public Page<ApiToken> listApiTokens(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return managementService.listApiTokens(PaginationUtils.pageable(page, size, 100, org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "createdAt")));
    }

    @PostMapping("/settings/api-tokens")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('ADMIN:CREATE')")
    @RequiresFeature(Feature.API_ACCESS)
    public TenantManagementService.CreatedApiTokenResponse createApiToken(
            @AuthenticationPrincipal TenantUserPrincipal principal,
            @Valid @RequestBody ApiTokenCreateDto dto
    ) {
        return managementService.createApiToken(principal.userId(), new TenantManagementService.CreateApiTokenCommand(
                dto.name(), dto.scopes(), dto.expiresAt()
        ));
    }

    @DeleteMapping("/settings/api-tokens/{tokenId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('ADMIN:DELETE')")
    @RequiresFeature(Feature.API_ACCESS)
    public void revokeApiToken(@PathVariable UUID tokenId) {
        managementService.revokeApiToken(tokenId);
    }

    @GetMapping("/settings/kv")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    public List<TenantSetting> listKvSettings() {
        return managementService.listSettings();
    }

    @PutMapping("/settings/kv")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public TenantSetting upsertKvSetting(@Valid @RequestBody SettingUpsertDto dto) {
        return managementService.upsertSetting(dto.settingKey(), dto.settingValue(), dto.valueType());
    }

    @GetMapping("/settings/sequences")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    public List<ReferenceSequence> listSequences() {
        return managementService.listReferenceSequences();
    }

    @PutMapping("/settings/sequences/{sequenceKey}")
    @PreAuthorize("hasAuthority('ADMIN:UPDATE')")
    public ReferenceSequence updateSequence(
            @PathVariable String sequenceKey,
            @Valid @RequestBody SequenceUpdateDto dto
    ) {
        return managementService.updateReferenceSequence(sequenceKey, dto.prefix(), dto.padding(), dto.nextValue());
    }

    @PostMapping("/settings/audit-events/query")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    @IdempotencyExempt(reason = "Read-only cursor-paged audit query exposed via POST")
    public AuditTrailQueryService.CursorPage<AuditTrailQueryService.AuditEntryDto> queryAuditEvents(
            @RequestBody(required = false) AuditTrailQueryService.AuditQueryRequest request
    ) {
        AuditTrailQueryService.AuditQueryRequest effective = request != null
                ? request
                : new AuditTrailQueryService.AuditQueryRequest(
                        null, null, null, null, null, null, null, null, null, null, null, null, null
                );
        return auditTrailQueryService.query(effective);
    }

    @GetMapping("/settings/audit-events/{id}")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    public AuditTrailQueryService.AuditEntryDetailDto getAuditEventDetail(@PathVariable UUID id) {
        return auditTrailQueryService.getDetail(id);
    }

    @GetMapping("/settings/audit-events/export")
    @PreAuthorize("hasAuthority('ADMIN:VIEW')")
    @RequiresFeature(Feature.IMPORT_EXPORT)
    public ResponseEntity<byte[]> exportAuditEventsCsv(
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String entityType,
            @RequestParam(required = false) UUID entityId,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String outcome,
            @RequestParam(required = false) String actorType,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) String correlationId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String search
    ) {
        byte[] csv = auditTrailQueryService.exportCsv(
                new AuditTrailQueryService.AuditQueryRequest(
                        null, null, category, entityType, entityId, action, outcome,
                        actorType, actorId, correlationId, from, to, search
                )
        );
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"audit-events.csv\"")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(csv);
    }
}
