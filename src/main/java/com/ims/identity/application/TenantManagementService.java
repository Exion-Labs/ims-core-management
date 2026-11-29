package com.ims.identity.application;

import com.ims.collaboration.spi.TabularExportPort;
import com.ims.common.audit.AuditEvent;
import com.ims.common.audit.AuditService;
import com.ims.common.sequence.ReferenceSequence;
import com.ims.common.sequence.ReferenceSequenceService;
import com.ims.config.security.JwtTokenService;
import com.ims.config.security.TenantAuthAndContextFilter;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.entitlement.spi.Feature;
import com.ims.entitlement.spi.RequiresFeature;
import com.ims.entitlement.spi.TenantUsageContributor;
import com.ims.identity.domain.model.ApiToken;
import com.ims.identity.domain.model.Permission;
import com.ims.identity.domain.model.Role;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.TenantSetting;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.domain.model.UserRoleAssignment;
import com.ims.identity.infrastructure.persistence.ApiTokenRepository;
import com.ims.identity.infrastructure.persistence.RoleRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.TenantSettingRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.infrastructure.persistence.UserRoleAssignmentRepository;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class TenantManagementService {

    public record MeResponse(
            UUID userId,
            String email,
            String fullName,
            UUID tenantId,
            String tenantName,
            String tenantSlug,
            String baseCurrency,
            String timezone,
            Set<String> permissions,
            String planCode,
            String planName,
            String subscriptionStatus,
            Instant subscriptionEndsAt,
            Set<String> enabledFeatures,
            Map<String, Long> limits,
            Map<String, Long> usage,
            List<EntitlementFacade.EffectiveFeature> featureDetails
    ) {}

    public record UserWithRolesView(
            UUID id,
            String email,
            String fullName,
            String status,
            Instant lastLoginAt,
            Instant createdAt,
            List<RoleSummary> roles
    ) {}

    public record RoleSummary(UUID id, String name) {}

    public record InviteUserCommand(String email, String fullName, List<UUID> roleIds) {}

    public record InviteUserResult(UserWithRolesView user, String inviteToken) {}

    public record CreateApiTokenCommand(String name, List<String> scopes, Instant expiresAt) {}

    public record CreatedApiTokenResponse(
            UUID id,
            String name,
            String tokenPrefix,
            String rawToken,
            List<String> scopes,
            Instant expiresAt,
            Instant createdAt
    ) {}

    private final TenantRepository tenantRepository;
    private final UserAccountRepository userAccountRepository;
    private final RoleRepository roleRepository;
    private final UserRoleAssignmentRepository userRoleAssignmentRepository;
    private final ApiTokenRepository apiTokenRepository;
    private final TenantSettingRepository tenantSettingRepository;
    private final ReferenceSequenceService referenceSequenceService;
    private final EntitlementFacade entitlementFacade;
    private final AuditService auditService;
    private final TabularExportPort tabularExportPort;
    private final PasswordEncoder passwordEncoder;
    private final List<TenantUsageContributor> usageContributors;

    public TenantManagementService(
            TenantRepository tenantRepository,
            UserAccountRepository userAccountRepository,
            RoleRepository roleRepository,
            UserRoleAssignmentRepository userRoleAssignmentRepository,
            ApiTokenRepository apiTokenRepository,
            TenantSettingRepository tenantSettingRepository,
            ReferenceSequenceService referenceSequenceService,
            EntitlementFacade entitlementFacade,
            AuditService auditService,
            TabularExportPort tabularExportPort,
            PasswordEncoder passwordEncoder,
            List<TenantUsageContributor> usageContributors
    ) {
        this.tenantRepository = tenantRepository;
        this.userAccountRepository = userAccountRepository;
        this.roleRepository = roleRepository;
        this.userRoleAssignmentRepository = userRoleAssignmentRepository;
        this.apiTokenRepository = apiTokenRepository;
        this.tenantSettingRepository = tenantSettingRepository;
        this.referenceSequenceService = referenceSequenceService;
        this.entitlementFacade = entitlementFacade;
        this.auditService = auditService;
        this.tabularExportPort = tabularExportPort;
        this.passwordEncoder = passwordEncoder;
        this.usageContributors = usageContributors;
    }

    @Transactional(readOnly = true)
    public MeResponse getMe(TenantUserPrincipal principal) {
        UUID tenantId = TenantContext.require();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));
        UserAccount user = userAccountRepository.findByTenantIdAndId(tenantId, principal.userId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        EntitlementFacade.EffectiveEntitlements entitlements = entitlementFacade.getEffectiveForCurrentTenant();

        long activeUsers = userAccountRepository.countByTenantIdAndStatusNot(tenantId, UserAccount.Status.DISABLED.name());
        long activeTokens = apiTokenRepository.findByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .filter(t -> !t.isRevoked())
                .count();

        Map<String, Long> usage = new LinkedHashMap<>();
        usage.put(Feature.MAX_USERS.name(), activeUsers);
        for (TenantUsageContributor contributor : usageContributors) {
            contributor.collectUsage().forEach((feature, count) -> usage.put(feature.name(), count));
        }
        usage.putIfAbsent(Feature.MAX_PARTS.name(), 0L);
        usage.putIfAbsent(Feature.MAX_LOCATIONS.name(), 0L);
        usage.put(Feature.MAX_WEBHOOKS.name(), 0L);
        usage.put(Feature.STORAGE_MB.name(), 0L);
        usage.put("ACTIVE_API_TOKENS", activeTokens);

        return new MeResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                tenant.getId(),
                tenant.getName(),
                tenant.getSlug(),
                tenant.getBaseCurrency(),
                tenant.getTimezone(),
                principal.permissions(),
                entitlements.planCode(),
                entitlements.planName(),
                entitlements.subscriptionStatus(),
                entitlements.subscriptionEndsAt(),
                entitlements.enabledFeatureKeys(),
                entitlements.limitsMap(),
                usage,
                List.copyOf(entitlements.features().values())
        );
    }

    @Transactional
    public Tenant updateOrganization(String name, String baseCurrency, String timezone, String logoUrl) {
        UUID tenantId = TenantContext.require();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));

        Map<String, Object> diffs = new LinkedHashMap<>();
        if (name != null && !name.isBlank() && !name.equals(tenant.getName())) {
            diffs.put("name", Map.of("from", tenant.getName(), "to", name.trim()));
            tenant.setName(name.trim());
            upsertSetting("org.name", name.trim(), "STRING");
        }
        if (baseCurrency != null && !baseCurrency.isBlank() && !baseCurrency.equalsIgnoreCase(tenant.getBaseCurrency())) {
            String upper = baseCurrency.trim().toUpperCase(Locale.ROOT);
            diffs.put("baseCurrency", Map.of("from", tenant.getBaseCurrency(), "to", upper));
            tenant.setBaseCurrency(upper);
            upsertSetting("org.base_currency", upper, "STRING");
        }
        if (timezone != null && !timezone.isBlank() && !timezone.equals(tenant.getTimezone())) {
            diffs.put("timezone", Map.of("from", tenant.getTimezone(), "to", timezone.trim()));
            tenant.setTimezone(timezone.trim());
            upsertSetting("org.timezone", timezone.trim(), "STRING");
        }
        if (logoUrl != null) {
            tenant.setLogoUrl(logoUrl.trim());
        }
        tenant.setUpdatedAt(Instant.now());
        Tenant saved = tenantRepository.save(tenant);
        if (!diffs.isEmpty()) {
            auditService.record("Tenant", saved.getId(), "UPDATE", diffs, null);
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public Page<UserWithRolesView> listUsers(String q, Pageable pageable) {
        UUID tenantId = TenantContext.require();
        String trimmedQ = (q != null && !q.isBlank()) ? q.trim() : null;
        Page<UserAccount> page = userAccountRepository.searchByTenantId(tenantId, trimmedQ, pageable);
        List<UserAccount> users = page.getContent();
        if (users.isEmpty()) {
            return page.map(u -> new UserWithRolesView(u.getId(), u.getEmail(), u.getFullName(), u.getStatus(), u.getLastLoginAt(), u.getCreatedAt(), List.of()));
        }
        List<UUID> userIds = users.stream().map(UserAccount::getId).toList();
        List<UserRoleAssignment> allAssignments = userRoleAssignmentRepository.findByUserIdIn(userIds);
        Set<UUID> roleIds = allAssignments.stream().map(UserRoleAssignment::getRoleId).collect(java.util.stream.Collectors.toSet());
        Map<UUID, Role> rolesById = new HashMap<>();
        if (!roleIds.isEmpty()) {
            for (Role r : roleRepository.findAllById(roleIds)) {
                rolesById.put(r.getId(), r);
            }
        }
        Map<UUID, List<RoleSummary>> rolesByUser = new HashMap<>();
        for (UserRoleAssignment a : allAssignments) {
            Role r = rolesById.get(a.getRoleId());
            if (r != null) {
                rolesByUser.computeIfAbsent(a.getUserId(), k -> new ArrayList<>())
                        .add(new RoleSummary(r.getId(), r.getName()));
            }
        }
        return page.map(u -> new UserWithRolesView(
                u.getId(), u.getEmail(), u.getFullName(), u.getStatus(),
                u.getLastLoginAt(), u.getCreatedAt(), rolesByUser.getOrDefault(u.getId(), List.of())
        ));
    }

    @Transactional
    public InviteUserResult inviteUser(InviteUserCommand cmd) {
        UUID tenantId = TenantContext.require();
        long currentCount = userAccountRepository.countByTenantIdAndStatusNot(tenantId, UserAccount.Status.DISABLED.name());
        entitlementFacade.requireWithinLimit(Feature.MAX_USERS, currentCount);

        String email = cmd.email().trim().toLowerCase(Locale.ROOT);
        if (userAccountRepository.existsByEmailIgnoreCase(email)) {
            throw new ConflictException("Email '" + email + "' is already registered.");
        }

        List<Role> rolesToAssign = new ArrayList<>();
        if (cmd.roleIds() != null) {
            for (UUID roleId : cmd.roleIds()) {
                Role role = roleRepository.findById(roleId)
                        .orElseThrow(() -> new ResourceNotFoundException("Role not found: " + roleId));
                rolesToAssign.add(role);
            }
        }

        String inviteToken = JwtTokenService.generateRandomToken(24);
        UserAccount invited = new UserAccount();
        invited.setTenantId(tenantId);
        invited.setEmail(email);
        invited.setFullName(cmd.fullName().trim());
        invited.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        invited.setStatus(UserAccount.Status.INVITED.name());
        invited.setInviteToken(inviteToken);
        invited = userAccountRepository.save(invited);

        List<RoleSummary> assignedSummaries = new ArrayList<>();
        for (Role r : rolesToAssign) {
            UserRoleAssignment assignment = new UserRoleAssignment();
            assignment.setUserId(invited.getId());
            assignment.setRoleId(r.getId());
            userRoleAssignmentRepository.save(assignment);
            assignedSummaries.add(new RoleSummary(r.getId(), r.getName()));
        }

        auditService.record("UserAccount", invited.getId(), "CREATE",
                Map.of("email", invited.getEmail(), "status", invited.getStatus()), "User invited");

        return new InviteUserResult(
                new UserWithRolesView(
                        invited.getId(), invited.getEmail(), invited.getFullName(), invited.getStatus(),
                        invited.getLastLoginAt(), invited.getCreatedAt(), assignedSummaries
                ),
                inviteToken
        );
    }

    @Transactional
    public UserWithRolesView updateUserRoles(UUID userId, List<UUID> roleIds) {
        UUID tenantId = TenantContext.require();
        UserAccount user = userAccountRepository.findByTenantIdAndId(tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        List<Role> verifiedRoles = new ArrayList<>();
        for (UUID roleId : roleIds) {
            Role role = roleRepository.findById(roleId)
                    .orElseThrow(() -> new ResourceNotFoundException("Role not found: " + roleId));
            verifiedRoles.add(role);
        }

        userRoleAssignmentRepository.deleteByUserId(user.getId());
        userRoleAssignmentRepository.flush();

        List<RoleSummary> summaries = new ArrayList<>();
        for (Role r : verifiedRoles) {
            UserRoleAssignment a = new UserRoleAssignment();
            a.setUserId(user.getId());
            a.setRoleId(r.getId());
            userRoleAssignmentRepository.save(a);
            summaries.add(new RoleSummary(r.getId(), r.getName()));
        }

        auditService.record("UserAccount", user.getId(), "PERMISSION_CHANGED",
                Map.of("roles", summaries.stream().map(RoleSummary::name).toList()), null);

        return new UserWithRolesView(
                user.getId(), user.getEmail(), user.getFullName(), user.getStatus(),
                user.getLastLoginAt(), user.getCreatedAt(), summaries
        );
    }

    @Transactional(readOnly = true)
    public List<Role> listRoles() {
        return roleRepository.findAllByOrderByNameAsc();
    }

    @Transactional(readOnly = true)
    public List<String> getAvailablePermissionsForTenant() {
        EntitlementFacade.EffectiveEntitlements entitlements = entitlementFacade.getEffectiveForCurrentTenant();
        boolean buildEnabled = entitlements.isEnabled(Feature.MANUFACTURING);
        boolean orderEnabled = entitlements.isEnabled(Feature.PURCHASING)
                || entitlements.isEnabled(Feature.SALES)
                || entitlements.isEnabled(Feature.RETURNS)
                || entitlements.isEnabled(Feature.TRANSFERS);

        List<String> available = new ArrayList<>();
        for (Permission p : Permission.values()) {
            if ("BUILD".equals(p.getDomain()) && !buildEnabled) {
                continue;
            }
            if ("ORDER".equals(p.getDomain()) && !orderEnabled) {
                continue;
            }
            available.add(p.getCode());
        }
        return available;
    }

    @Transactional
    public Role createRole(String name, String description, List<String> permissions) {
        if (roleRepository.findByName(name.trim()).isPresent()) {
            throw new ConflictException("Role '" + name + "' already exists.");
        }
        Set<String> allowed = new LinkedHashSet<>(getAvailablePermissionsForTenant());
        List<String> filtered = permissions.stream().filter(allowed::contains).toList();

        Role role = new Role();
        role.setName(name.trim());
        role.setDescription(description);
        role.setSystemRole(false);
        role.setPermissions(filtered);
        return roleRepository.save(role);
    }

    @Transactional
    public Role updateRole(UUID roleId, String name, String description, List<String> permissions) {
        Role role = roleRepository.findById(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found"));
        Set<String> allowed = new LinkedHashSet<>(getAvailablePermissionsForTenant());
        List<String> filtered = permissions.stream().filter(allowed::contains).toList();

        if (name != null && !name.isBlank() && !role.isSystemRole()) {
            role.setName(name.trim());
        }
        if (description != null) {
            role.setDescription(description);
        }
        role.setPermissions(filtered);
        Role saved = roleRepository.save(role);
        auditService.record("Role", saved.getId(), "PERMISSION_CHANGED",
                Map.of("roleName", saved.getName(), "permissions", filtered), null);
        return saved;
    }

    @Transactional
    public void deleteRole(UUID roleId) {
        Role role = roleRepository.findById(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found"));
        if (role.isSystemRole()) {
            throw new ValidationException("System roles cannot be deleted.");
        }
        roleRepository.delete(role);
    }

    @Transactional(readOnly = true)
    @RequiresFeature(Feature.API_ACCESS)
    public Page<ApiToken> listApiTokens(Pageable pageable) {
        UUID tenantId = TenantContext.require();
        return apiTokenRepository.findByTenantIdOrderByCreatedAtDesc(tenantId, pageable);
    }

    @Transactional
    @RequiresFeature(Feature.API_ACCESS)
    public CreatedApiTokenResponse createApiToken(UUID userId, CreateApiTokenCommand cmd) {
        UUID tenantId = TenantContext.require();
        String randomSecret = JwtTokenService.generateRandomToken(28);
        String rawToken = TenantAuthAndContextFilter.API_TOKEN_PREFIX + randomSecret;
        String prefix = rawToken.substring(0, Math.min(16, rawToken.length()));

        Set<String> allowed = new LinkedHashSet<>(getAvailablePermissionsForTenant());
        List<String> scopes = (cmd.scopes() == null || cmd.scopes().isEmpty())
                ? List.copyOf(allowed)
                : cmd.scopes().stream().filter(allowed::contains).toList();

        ApiToken token = new ApiToken();
        token.setTenantId(tenantId);
        token.setUserId(userId);
        token.setName(cmd.name().trim());
        token.setTokenPrefix(prefix);
        token.setTokenHash(JwtTokenService.sha256Hex(rawToken));
        token.setScopes(String.join(",", scopes));
        token.setExpiresAt(cmd.expiresAt());
        token = apiTokenRepository.save(token);

        auditService.record("ApiToken", token.getId(), "TOKEN_CREATED",
                Map.of("name", token.getName(), "prefix", token.getTokenPrefix(), "scopes", scopes), null);

        return new CreatedApiTokenResponse(
                token.getId(),
                token.getName(),
                token.getTokenPrefix(),
                rawToken,
                scopes,
                token.getExpiresAt(),
                token.getCreatedAt()
        );
    }

    @Transactional
    @RequiresFeature(Feature.API_ACCESS)
    public void revokeApiToken(UUID tokenId) {
        UUID tenantId = TenantContext.require();
        ApiToken token = apiTokenRepository.findByTenantIdAndId(tenantId, tokenId)
                .orElseThrow(() -> new ResourceNotFoundException("API token not found"));
        token.setRevoked(true);
        apiTokenRepository.save(token);
        auditService.record("ApiToken", token.getId(), "TOKEN_REVOKED",
                Map.of("name", token.getName(), "prefix", token.getTokenPrefix()), null);
    }

    @Transactional(readOnly = true)
    public List<TenantSetting> listSettings() {
        return tenantSettingRepository.findAllByOrderBySettingKeyAsc();
    }

    @Transactional
    public TenantSetting upsertSetting(String key, String value, String valueType) {
        TenantSetting setting = tenantSettingRepository.findBySettingKey(key)
                .orElseGet(() -> {
                    TenantSetting s = new TenantSetting();
                    s.setSettingKey(key);
                    s.setValueType(valueType != null ? valueType : "STRING");
                    return s;
                });
        setting.setSettingValue(value);
        if (valueType != null) {
            setting.setValueType(valueType);
        }
        return tenantSettingRepository.save(setting);
    }

    @Transactional(readOnly = true)
    public List<ReferenceSequence> listReferenceSequences() {
        return referenceSequenceService.listAll();
    }

    @Transactional
    public ReferenceSequence updateReferenceSequence(String sequenceKey, String prefix, int padding, long nextValue) {
        return referenceSequenceService.updateFormat(sequenceKey, prefix, padding, nextValue);
    }

    @Transactional(readOnly = true)
    public Page<AuditEvent> searchAuditEvents(
            String entityType,
            UUID entityId,
            UUID actorId,
            String action,
            Instant from,
            Instant to,
            Pageable pageable
    ) {
        return auditService.search(entityType, entityId, actorId, action, from, to, pageable);
    }

    @Transactional(readOnly = true)
    public byte[] exportAuditEventsCsv(String entityType, UUID entityId, UUID actorId, String action, Instant from, Instant to) {
        List<String> headers = List.of("Occurred At", "Actor Type", "Actor", "Action", "Entity Type", "Entity ID", "Support Session", "Changes");
        List<List<String>> rows = new ArrayList<>();
        int page = 0;
        final int batchSize = 500;
        final int maxExportRows = 50_000;
        Page<AuditEvent> slice;
        do {
            slice = auditService.search(entityType, entityId, actorId, action, from, to, org.springframework.data.domain.PageRequest.of(page, batchSize));
            for (AuditEvent e : slice.getContent()) {
                rows.add(List.of(
                        e.getOccurredAt().toString(),
                        e.getActorType(),
                        e.getActorName() != null ? e.getActorName() : "",
                        e.getAction(),
                        e.getEntityType(),
                        e.getEntityId() != null ? e.getEntityId().toString() : "",
                        e.getSupportSessionId() != null ? e.getSupportSessionId().toString() : "",
                        e.getChanges().toString()
                ));
                if (rows.size() >= maxExportRows) {
                    break;
                }
            }
            page++;
        } while (slice.hasNext() && rows.size() < maxExportRows);
        return tabularExportPort.exportCsv(headers, rows, "AuditEvent");
    }
}
