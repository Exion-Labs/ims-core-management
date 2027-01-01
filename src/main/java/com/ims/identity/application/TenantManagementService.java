package com.ims.identity.application;

import com.ims.collaboration.spi.TabularExportPort;
import com.ims.common.audit.AuditEvent;
import com.ims.common.audit.AuditEventRepository;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.IdentityAuditEntry;
import com.ims.common.audit.snapshot.IdentitySnapshots.ApiTokenSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.OrganizationSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.RoleSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.TenantSettingSnapshot;
import com.ims.common.audit.snapshot.IdentitySnapshots.UserSnapshot;
import com.ims.common.email.EmailQueue;
import com.ims.common.email.EmailTemplate;
import com.ims.common.ratelimit.RequestRateLimiter;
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
import com.ims.identity.domain.model.BusinessVertical;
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
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.RateLimitedException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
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
            String businessVertical,
            String tenantAddress,
            String tenantPhone,
            String billTerms,
            String billStyle,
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

    /**
     * Details printed on bills. Null keeps the current value. An empty text clears {@code address}, {@code phone} and
     * {@code terms} only. {@code style} is STANDARD or CASH_CREDIT_MEMO, and STANDARD restores the standard layout.
     */
    public record BillDetails(String address, String phone, String terms, String style) {
        static final BillDetails UNCHANGED = new BillDetails(null, null, null, null);
    }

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

    public record InviteUserResult(UserWithRolesView user) {}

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

    private static final RequestRateLimiter.Limit RESEND_PER_MINUTE = new RequestRateLimiter.Limit(1, Duration.ofMinutes(1));
    private static final RequestRateLimiter.Limit RESEND_PER_HOUR = new RequestRateLimiter.Limit(5, Duration.ofHours(1));

    private final TenantRepository tenantRepository;
    private final UserAccountRepository userAccountRepository;
    private final RoleRepository roleRepository;
    private final UserRoleAssignmentRepository userRoleAssignmentRepository;
    private final ApiTokenRepository apiTokenRepository;
    private final TenantSettingRepository tenantSettingRepository;
    private final ReferenceSequenceService referenceSequenceService;
    private final EntitlementFacade entitlementFacade;
    private final DashboardService dashboardService;
    private final AuditRecorder auditRecorder;
    private final AuditEventRepository auditEventRepository;
    private final TabularExportPort tabularExportPort;
    private final PasswordEncoder passwordEncoder;
    private final List<TenantUsageContributor> usageContributors;
    private final EmailQueue emailQueue;
    private final RequestRateLimiter rateLimiter;

    public TenantManagementService(
            TenantRepository tenantRepository,
            UserAccountRepository userAccountRepository,
            RoleRepository roleRepository,
            UserRoleAssignmentRepository userRoleAssignmentRepository,
            ApiTokenRepository apiTokenRepository,
            TenantSettingRepository tenantSettingRepository,
            ReferenceSequenceService referenceSequenceService,
            EntitlementFacade entitlementFacade,
            DashboardService dashboardService,
            AuditRecorder auditRecorder,
            AuditEventRepository auditEventRepository,
            TabularExportPort tabularExportPort,
            PasswordEncoder passwordEncoder,
            List<TenantUsageContributor> usageContributors,
            EmailQueue emailQueue,
            RequestRateLimiter rateLimiter
    ) {
        this.tenantRepository = tenantRepository;
        this.userAccountRepository = userAccountRepository;
        this.roleRepository = roleRepository;
        this.userRoleAssignmentRepository = userRoleAssignmentRepository;
        this.apiTokenRepository = apiTokenRepository;
        this.tenantSettingRepository = tenantSettingRepository;
        this.referenceSequenceService = referenceSequenceService;
        this.entitlementFacade = entitlementFacade;
        this.dashboardService = dashboardService;
        this.auditRecorder = auditRecorder;
        this.auditEventRepository = auditEventRepository;
        this.tabularExportPort = tabularExportPort;
        this.passwordEncoder = passwordEncoder;
        this.usageContributors = usageContributors;
        this.emailQueue = emailQueue;
        this.rateLimiter = rateLimiter;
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
                tenant.getBusinessVertical(),
                tenant.getAddress(),
                tenant.getPhone(),
                tenant.getBillTerms(),
                tenant.getBillStyle(),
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
        return updateOrganization(name, baseCurrency, timezone, logoUrl, null, false, BillDetails.UNCHANGED);
    }

    @Transactional
    public Tenant updateOrganization(
            String name,
            String baseCurrency,
            String timezone,
            String logoUrl,
            String businessVertical,
            boolean applyDashboardPreset,
            BillDetails bill
    ) {
        UUID tenantId = TenantContext.require();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));

        OrganizationSnapshot before = toOrganizationSnapshot(tenant);
        if (name != null && !name.isBlank() && !name.equals(tenant.getName())) {
            tenant.setName(name.trim());
            syncMirrorSetting("org.name", name.trim(), "STRING");
        }
        if (baseCurrency != null && !baseCurrency.isBlank() && !baseCurrency.trim().equalsIgnoreCase(tenant.getBaseCurrency())) {
            throw new BusinessRuleException(
                    "Base currency is locked to " + tenant.getBaseCurrency() + " and cannot be changed after tenant creation"
            );
        }
        if (timezone != null && !timezone.isBlank() && !timezone.equals(tenant.getTimezone())) {
            tenant.setTimezone(timezone.trim());
            syncMirrorSetting("org.timezone", timezone.trim(), "STRING");
        }
        if (logoUrl != null) {
            tenant.setLogoUrl(logoUrl.trim());
        }
        if (bill.address() != null) {
            tenant.setAddress(bill.address());
        }
        if (bill.phone() != null) {
            tenant.setPhone(bill.phone());
        }
        if (bill.terms() != null) {
            tenant.setBillTerms(bill.terms());
        }
        if (bill.style() != null) {
            tenant.setBillStyle(bill.style());
        }
        if (businessVertical != null && !businessVertical.isBlank() && !businessVertical.trim().equalsIgnoreCase(tenant.getBusinessVertical())) {
            throw new BusinessRuleException(
                    "Business type is locked to " + tenant.getBusinessVertical() + " and cannot be changed after tenant creation"
            );
        }
        tenant.setUpdatedAt(Instant.now());
        Tenant saved = tenantRepository.save(tenant);
        if (applyDashboardPreset) {
            dashboardService.applyTenantPreset(BusinessVertical.fromString(saved.getBusinessVertical()));
        }
        auditRecorder.record(IdentityAuditEntry.editOrganization(before, toOrganizationSnapshot(saved)));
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

        UserAccount invited = new UserAccount();
        invited.setTenantId(tenantId);
        invited.setEmail(email);
        invited.setFullName(cmd.fullName().trim());
        invited.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        invited.setStatus(UserAccount.Status.INVITED.name());
        invited = userAccountRepository.save(invited);

        List<RoleSummary> assignedSummaries = new ArrayList<>();
        for (Role r : rolesToAssign) {
            UserRoleAssignment assignment = new UserRoleAssignment();
            assignment.setUserId(invited.getId());
            assignment.setRoleId(r.getId());
            userRoleAssignmentRepository.save(assignment);
            assignedSummaries.add(new RoleSummary(r.getId(), r.getName()));
        }

        List<String> roleNames = assignedSummaries.stream().map(RoleSummary::name).sorted().toList();
        auditRecorder.record(IdentityAuditEntry.inviteUser(new UserSnapshot(
                invited.getId(), invited.getEmail(), invited.getFullName(), invited.getStatus(), roleNames
        )));
        emailQueue.enqueue(EmailTemplate.USER_INVITE, tenantId, invited.getId());

        return new InviteUserResult(
                new UserWithRolesView(
                        invited.getId(), invited.getEmail(), invited.getFullName(), invited.getStatus(),
                        invited.getLastLoginAt(), invited.getCreatedAt(), assignedSummaries
                )
        );
    }

    /** Sends a new invitation. Links in earlier invitation emails stop working once it is sent. */
    @Transactional
    public void resendInvite(UUID userId) {
        UUID tenantId = TenantContext.require();
        UserAccount user = userAccountRepository.findByTenantIdAndId(tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userId));
        if (!UserAccount.Status.INVITED.name().equals(user.getStatus())) {
            throw new ConflictException("This user has already accepted the invitation or is disabled.");
        }
        if (!rateLimiter.tryAcquire("invite-resend:" + userId, RESEND_PER_MINUTE, RESEND_PER_HOUR)) {
            throw new RateLimitedException("This invitation was sent recently. Please wait before sending it again.");
        }
        emailQueue.enqueue(EmailTemplate.USER_INVITE, tenantId, userId);
        List<String> roleNames = userRoleAssignmentRepository.findByUserId(userId).stream()
                .map(a -> roleRepository.findById(a.getRoleId()).map(Role::getName).orElse(null))
                .filter(java.util.Objects::nonNull)
                .sorted()
                .toList();
        auditRecorder.record(IdentityAuditEntry.inviteUser(new UserSnapshot(
                user.getId(), user.getEmail(), user.getFullName(), user.getStatus(), roleNames
        )));
    }

    @Transactional
    public UserWithRolesView updateUserRoles(UUID actorUserId, UUID userId, List<UUID> roleIds) {
        if (userId.equals(actorUserId)) {
            throw new ForbiddenException("You cannot change your own role. Ask another administrator to change it.");
        }
        UUID tenantId = TenantContext.require();
        UserAccount user = userAccountRepository.findByTenantIdAndId(tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        List<String> beforeRoleNames = userRoleAssignmentRepository.findByUserId(user.getId()).stream()
                .map(a -> roleRepository.findById(a.getRoleId()).map(Role::getName).orElse(null))
                .filter(java.util.Objects::nonNull)
                .sorted()
                .toList();
        UserSnapshot beforeUser = new UserSnapshot(user.getId(), user.getEmail(), user.getFullName(), user.getStatus(), beforeRoleNames);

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

        List<String> afterRoleNames = summaries.stream().map(RoleSummary::name).sorted().toList();
        UserSnapshot afterUser = new UserSnapshot(user.getId(), user.getEmail(), user.getFullName(), user.getStatus(), afterRoleNames);
        auditRecorder.record(IdentityAuditEntry.assignRoles(beforeUser, afterUser));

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
                || entitlements.isEnabled(Feature.APPOINTMENTS)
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
        Role saved = roleRepository.save(role);
        auditRecorder.record(IdentityAuditEntry.createRole(toRoleSnapshot(saved)));
        return saved;
    }

    @Transactional
    public Role updateRole(UUID roleId, String name, String description, List<String> permissions) {
        Role role = roleRepository.findById(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found"));
        RoleSnapshot before = toRoleSnapshot(role);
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
        auditRecorder.record(IdentityAuditEntry.editRole(before, toRoleSnapshot(saved)));
        return saved;
    }

    @Transactional
    public void deleteRole(UUID roleId) {
        Role role = roleRepository.findById(roleId)
                .orElseThrow(() -> new ResourceNotFoundException("Role not found"));
        if (role.isSystemRole()) {
            throw new ValidationException("System roles cannot be deleted.");
        }
        RoleSnapshot before = toRoleSnapshot(role);
        roleRepository.delete(role);
        auditRecorder.record(IdentityAuditEntry.deleteRole(before));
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

        auditRecorder.record(IdentityAuditEntry.createApiToken(toApiTokenSnapshot(token, scopes)));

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
        ApiTokenSnapshot before = toApiTokenSnapshot(token, parseScopes(token.getScopes()));
        token.setRevoked(true);
        ApiToken saved = apiTokenRepository.save(token);
        auditRecorder.record(IdentityAuditEntry.revokeApiToken(before, toApiTokenSnapshot(saved, parseScopes(saved.getScopes()))));
    }

    @Transactional(readOnly = true)
    public List<TenantSetting> listSettings() {
        return tenantSettingRepository.findAllByOrderBySettingKeyAsc();
    }

    @Transactional
    public TenantSetting upsertSetting(String key, String value, String valueType) {
        TenantSetting existing = tenantSettingRepository.findBySettingKey(key).orElse(null);
        TenantSettingSnapshot before = existing != null ? toSettingSnapshot(existing) : null;
        TenantSetting saved = syncMirrorSetting(key, value, valueType);
        auditRecorder.record(IdentityAuditEntry.upsertSetting(before, toSettingSnapshot(saved)));
        return saved;
    }

    private TenantSetting syncMirrorSetting(String key, String value, String valueType) {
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

    private OrganizationSnapshot toOrganizationSnapshot(Tenant t) {
        return new OrganizationSnapshot(t.getId(), t.getName(), t.getSlug(), t.getStatus(),
                t.getBaseCurrency(), t.getTimezone(), t.getLogoUrl(),
                t.getAddress(), t.getPhone(), t.getBillTerms(), t.getBillStyle());
    }

    private RoleSnapshot toRoleSnapshot(Role r) {
        return new RoleSnapshot(r.getId(), r.getName(), r.getDescription(), r.isSystemRole(),
                r.getPermissions() != null ? List.copyOf(r.getPermissions()) : List.of());
    }

    private ApiTokenSnapshot toApiTokenSnapshot(ApiToken t, List<String> scopes) {
        return new ApiTokenSnapshot(t.getId(), t.getName(), t.getTokenPrefix(), scopes, t.getExpiresAt(), t.isRevoked());
    }

    private TenantSettingSnapshot toSettingSnapshot(TenantSetting s) {
        return new TenantSettingSnapshot(s.getId(), s.getSettingKey(), s.getSettingValue(), s.getValueType());
    }

    private List<String> parseScopes(String scopesCsv) {
        if (scopesCsv == null || scopesCsv.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(scopesCsv.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
