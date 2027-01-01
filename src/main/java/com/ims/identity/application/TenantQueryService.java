package com.ims.identity.application;

import com.ims.config.tenant.TenantContext;
import com.ims.identity.domain.model.ApiToken;
import com.ims.identity.domain.model.BillStyle;
import com.ims.identity.domain.model.Role;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.model.UserAccount;
import com.ims.identity.domain.model.UserRoleAssignment;
import com.ims.identity.infrastructure.persistence.ApiTokenRepository;
import com.ims.identity.infrastructure.persistence.RoleRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.identity.infrastructure.persistence.UserAccountRepository;
import com.ims.identity.infrastructure.persistence.UserRoleAssignmentRepository;
import com.ims.identity.spi.TenantReadPort;
import com.ims.shared.exception.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class TenantQueryService implements TenantReadPort {

    private final TenantRepository tenantRepository;
    private final UserAccountRepository userAccountRepository;
    private final ApiTokenRepository apiTokenRepository;
    private final UserRoleAssignmentRepository userRoleAssignmentRepository;
    private final RoleRepository roleRepository;

    public TenantQueryService(
            TenantRepository tenantRepository,
            UserAccountRepository userAccountRepository,
            ApiTokenRepository apiTokenRepository,
            UserRoleAssignmentRepository userRoleAssignmentRepository,
            RoleRepository roleRepository
    ) {
        this.tenantRepository = tenantRepository;
        this.userAccountRepository = userAccountRepository;
        this.apiTokenRepository = apiTokenRepository;
        this.userRoleAssignmentRepository = userRoleAssignmentRepository;
        this.roleRepository = roleRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public String getCurrentTenantBaseCurrency() {
        UUID tenantId = TenantContext.require();
        return tenantRepository.findById(tenantId)
                .map(Tenant::getBaseCurrency)
                .orElse("USD");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TenantSummary> findById(UUID tenantId) {
        return tenantRepository.findById(tenantId).map(this::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BillProfile> findBillProfile(UUID tenantId) {
        return tenantRepository.findById(tenantId).map(t -> new BillProfile(
                t.getName(), t.getAddress(), t.getPhone(), t.getBillTerms(),
                BillStyle.CASH_CREDIT_MEMO.name().equals(t.getBillStyle())));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TenantSummary> findBySlug(String slug) {
        return tenantRepository.findBySlug(slug).map(this::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsBySlug(String slug) {
        return tenantRepository.existsBySlug(slug);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TenantSummary> findAll() {
        return tenantRepository.findAll().stream().map(this::toSummary).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public org.springframework.data.domain.Page<TenantSummary> findPage(String q, org.springframework.data.domain.Pageable pageable) {
        return tenantRepository.searchPage(q == null ? "" : q.trim(), pageable).map(this::toSummary);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, Long> countUsersByTenantIds(Collection<UUID> tenantIds) {
        Map<UUID, Long> counts = new HashMap<>();
        if (tenantIds == null || tenantIds.isEmpty()) {
            return counts;
        }
        for (Object[] row : userAccountRepository.countUsersGroupedByTenantId(tenantIds)) {
            counts.put((UUID) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    @Override
    @Transactional(readOnly = true)
    public long countUsersForTenant(UUID tenantId) {
        return userAccountRepository.countByTenantId(tenantId);
    }

    @Override
    @Transactional
    public TenantSummary updateStatus(UUID tenantId, String status) {
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));
        tenant.setStatus(status.trim().toUpperCase(Locale.ROOT));
        return toSummary(tenantRepository.saveAndFlush(tenant));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ActiveUserSummary> findFirstActiveUser(UUID tenantId) {
        return userAccountRepository.findByTenantIdOrderByCreatedAtAsc(tenantId).stream()
                .filter(u -> UserAccount.Status.ACTIVE.name().equals(u.getStatus()))
                .findFirst()
                .map(u -> new ActiveUserSummary(u.getId(), u.getTenantId(), u.getEmail(), u.getFullName()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> findActiveUserIdsWithAnyPermission(UUID tenantId, Collection<String> permissionCodes) {
        if (permissionCodes == null || permissionCodes.isEmpty()) {
            return List.of();
        }
        List<UserAccount> activeUsers = userAccountRepository.findByTenantIdOrderByCreatedAtAsc(tenantId).stream()
                .filter(u -> UserAccount.Status.ACTIVE.name().equals(u.getStatus()))
                .toList();
        if (activeUsers.isEmpty()) {
            return List.of();
        }
        List<UUID> activeUserIds = activeUsers.stream().map(UserAccount::getId).toList();
        List<UserRoleAssignment> assignments = userRoleAssignmentRepository.findByUserIdIn(activeUserIds);
        if (assignments.isEmpty()) {
            return List.of();
        }
        Set<UUID> roleIds = assignments.stream().map(UserRoleAssignment::getRoleId).collect(Collectors.toSet());
        Set<UUID> matchingRoleIds = roleRepository.findAllById(roleIds).stream()
                .filter(r -> r.getPermissions().stream().anyMatch(permissionCodes::contains))
                .map(Role::getId)
                .collect(Collectors.toSet());
        return assignments.stream()
                .filter(a -> matchingRoleIds.contains(a.getRoleId()))
                .map(UserRoleAssignment::getUserId)
                .distinct()
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ApiTokenPrincipal> authenticateApiToken(String tokenHash) {
        Optional<ApiToken> tokenOpt = apiTokenRepository.findByTokenHash(tokenHash);
        if (tokenOpt.isEmpty()) {
            return Optional.empty();
        }
        ApiToken apiToken = tokenOpt.get();
        if (apiToken.isRevoked() || (apiToken.getExpiresAt() != null && apiToken.getExpiresAt().isBefore(Instant.now()))) {
            return Optional.empty();
        }
        Optional<UserAccount> userOpt = userAccountRepository.findByTenantIdAndId(apiToken.getTenantId(), apiToken.getUserId());
        if (userOpt.isEmpty() || !UserAccount.Status.ACTIVE.name().equals(userOpt.get().getStatus())) {
            return Optional.empty();
        }
        UserAccount user = userOpt.get();
        Set<String> scopes = Arrays.stream(apiToken.getScopes().split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
        return Optional.of(new ApiTokenPrincipal(
                user.getId(),
                apiToken.getTenantId(),
                user.getEmail(),
                user.getFullName(),
                scopes,
                apiToken.getId()
        ));
    }

    private TenantSummary toSummary(Tenant t) {
        return new TenantSummary(
                t.getId(),
                t.getName(),
                t.getSlug(),
                t.getStatus(),
                t.getBaseCurrency(),
                t.getTimezone(),
                t.getBusinessVertical(),
                t.getCreatedAt()
        );
    }
}
