package com.ims.platform;

import com.ims.catalog.spi.CatalogReadPort;
import com.ims.common.audit.ActorType;
import com.ims.common.audit.AuditContext;
import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.AuditSource;
import com.ims.common.audit.IdentityAuditEntry;
import com.ims.common.audit.snapshot.IdentitySnapshots.SupportSessionSnapshot;
import com.ims.entitlement.spi.EntitlementAdminPort;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.common.outbox.OutboxEvent;
import com.ims.common.outbox.OutboxEventRepository;
import com.ims.config.security.JwtTokenService;
import com.ims.config.tenant.TenantContext;
import com.ims.identity.spi.TenantProvisioningPort;
import com.ims.identity.spi.TenantReadPort;
import com.ims.stock.spi.StockReadPort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class PlatformService implements ApplicationRunner {

    public record PlatformUserView(UUID id, String email, String fullName, String role, boolean active) {}
    public record PlatformLoginResponse(String accessToken, PlatformUserView user) {}

    public record TenantSummaryView(
            UUID id,
            String name,
            String slug,
            String status,
            String baseCurrency,
            String businessVertical,
            String planCode,
            String planName,
            long userCount,
            Instant createdAt
    ) {
        public TenantSummaryView(
                UUID id,
                String name,
                String slug,
                String status,
                String baseCurrency,
                String planCode,
                String planName,
                long userCount,
                Instant createdAt
        ) {
            this(id, name, slug, status, baseCurrency, "TRADE_SPAREPARTS", planCode, planName, userCount, createdAt);
        }
    }

    public record PlanFeatureView(String featureKey, boolean enabled, Long limitValue) {}
    public record PlanView(UUID id, String code, String name, String description, List<PlanFeatureView> features) {}

    public record SupportSessionResponse(
            UUID sessionId,
            UUID targetTenantId,
            String targetTenantSlug,
            String impersonationToken,
            Instant expiresAt,
            String reason
    ) {}

    private final PlatformUserRepository platformUserRepository;
    private final TenantUsageSnapshotRepository usageSnapshotRepository;
    private final SupportSessionRepository supportSessionRepository;
    private final PlatformAuditLogRepository platformAuditLogRepository;
    private final PlatformAuditRecorder platformAuditRecorder;
    private final TenantReadPort tenantReadPort;
    private final EntitlementAdminPort entitlementAdminPort;
    private final EntitlementFacade entitlementFacade;
    private final OutboxEventRepository outboxEventRepository;
    private final AuditRecorder auditRecorder;
    private final CatalogReadPort catalogReadPort;
    private final StockReadPort stockReadPort;
    private final JwtTokenService jwtTokenService;
    private final PasswordEncoder passwordEncoder;
    private final TenantProvisioningPort tenantProvisioningPort;
    private final String adminEmail;
    private final String adminPassword;

    public PlatformService(
            PlatformUserRepository platformUserRepository,
            TenantUsageSnapshotRepository usageSnapshotRepository,
            SupportSessionRepository supportSessionRepository,
            PlatformAuditLogRepository platformAuditLogRepository,
            PlatformAuditRecorder platformAuditRecorder,
            TenantReadPort tenantReadPort,
            EntitlementAdminPort entitlementAdminPort,
            EntitlementFacade entitlementFacade,
            OutboxEventRepository outboxEventRepository,
            AuditRecorder auditRecorder,
            CatalogReadPort catalogReadPort,
            StockReadPort stockReadPort,
            JwtTokenService jwtTokenService,
            PasswordEncoder passwordEncoder,
            TenantProvisioningPort tenantProvisioningPort,
            @Value("${ims.platform.admin-email:platform@ims.dev}") String adminEmail,
            @Value("${ims.platform.admin-password:Password123!}") String adminPassword
    ) {
        this.platformUserRepository = platformUserRepository;
        this.usageSnapshotRepository = usageSnapshotRepository;
        this.supportSessionRepository = supportSessionRepository;
        this.platformAuditLogRepository = platformAuditLogRepository;
        this.platformAuditRecorder = platformAuditRecorder;
        this.tenantReadPort = tenantReadPort;
        this.entitlementAdminPort = entitlementAdminPort;
        this.entitlementFacade = entitlementFacade;
        this.outboxEventRepository = outboxEventRepository;
        this.auditRecorder = auditRecorder;
        this.catalogReadPort = catalogReadPort;
        this.stockReadPort = stockReadPort;
        this.jwtTokenService = jwtTokenService;
        this.passwordEncoder = passwordEncoder;
        this.tenantProvisioningPort = tenantProvisioningPort;
        this.adminEmail = (adminEmail == null || adminEmail.isBlank()) ? "platform@ims.dev" : adminEmail.trim();
        this.adminPassword = (adminPassword == null || adminPassword.isBlank()) ? "Password123!" : adminPassword;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        PlatformUser existing = platformUserRepository.findByEmailIgnoreCase(adminEmail).orElse(null);
        if (existing == null) {
            PlatformUser admin = new PlatformUser();
            admin.setEmail(adminEmail);
            admin.setFullName("IMS Platform Operator");
            admin.setPasswordHash(passwordEncoder.encode(adminPassword));
            admin.setRole("PLATFORM_ADMIN");
            admin.setActive(true);
            platformUserRepository.saveAndFlush(admin);
        } else if (!passwordEncoder.matches(adminPassword, existing.getPasswordHash())) {
            existing.setPasswordHash(passwordEncoder.encode(adminPassword));
            existing.setActive(true);
            platformUserRepository.saveAndFlush(existing);
        }
    }

    @Transactional(readOnly = true)
    public PlatformLoginResponse login(String email, String password) {
        String normalizedEmail = email != null ? email.trim() : "";
        PlatformUser user = platformUserRepository.findByEmailIgnoreCase(normalizedEmail)
                .filter(PlatformUser::isActive)
                .orElse(null);
        if (user == null) {
            platformAuditRecorder.recordInNewTransaction(
                    PlatformAuditEntry.operatorLoginRejected(null, normalizedEmail, "UNKNOWN_OR_INACTIVE_OPERATOR")
            );
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            platformAuditRecorder.recordInNewTransaction(
                    PlatformAuditEntry.operatorLoginRejected(user.getId(), user.getEmail(), "INVALID_PASSWORD")
            );
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        }
        platformAuditRecorder.recordInNewTransaction(
                PlatformAuditEntry.operatorLoginSuccess(user.getId(), user.getEmail(), user.getRole())
        );
        String token = jwtTokenService.createPlatformAccessToken(user.getId(), user.getEmail(), user.getFullName(), user.getRole());
        return new PlatformLoginResponse(token, new PlatformUserView(user.getId(), user.getEmail(), user.getFullName(), user.getRole(), user.isActive()));
    }

    @Transactional(readOnly = true)
    public Page<TenantSummaryView> listTenants(String q, Pageable pageable) {
        Page<TenantReadPort.TenantSummary> page = tenantReadPort.findPage(q, pageable);
        List<UUID> ids = page.getContent().stream().map(TenantReadPort.TenantSummary::id).toList();
        if (ids.isEmpty()) {
            return page.map(t -> new TenantSummaryView(
                    t.id(), t.name(), t.slug(), t.status(), t.baseCurrency(),
                    t.businessVertical(), "NONE", "None", 0L, t.createdAt()
            ));
        }
        Map<UUID, EntitlementAdminPort.TenantPlanSummary> plans = entitlementAdminPort.getTenantPlanSummaries(ids);
        Map<UUID, Long> userCounts = tenantReadPort.countUsersByTenantIds(ids);

        return page.map(t -> toTenantSummaryView(t, plans.get(t.id()), userCounts.getOrDefault(t.id(), 0L)));
    }

    private TenantSummaryView getTenantSummary(UUID tenantId) {
        TenantReadPort.TenantSummary t = tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        Map<UUID, EntitlementAdminPort.TenantPlanSummary> plans = entitlementAdminPort.getTenantPlanSummaries(List.of(tenantId));
        long userCount = tenantReadPort.countUsersForTenant(tenantId);
        return toTenantSummaryView(t, plans.get(tenantId), userCount);
    }

    private TenantSummaryView toTenantSummaryView(
            TenantReadPort.TenantSummary t,
            EntitlementAdminPort.TenantPlanSummary plan,
            long userCount
    ) {
        return new TenantSummaryView(
                t.id(),
                t.name(),
                t.slug(),
                t.status(),
                t.baseCurrency(),
                t.businessVertical(),
                plan != null ? plan.planCode() : "NONE",
                plan != null ? plan.planName() : "None",
                userCount,
                t.createdAt()
        );
    }

    public TenantSummaryView createTenant(
            JwtTokenService.PlatformUserPrincipal actor,
            TenantProvisioningPort.ProvisionTenantCommand cmd
    ) {
        TenantProvisioningPort.AuthTokensResponse tokens = tenantProvisioningPort.registerTenant(cmd, true);
        platformAuditRecorder.recordInNewTransaction(PlatformAuditEntry.tenantCreated(actor, tokens.tenantId(), tokens.tenantSlug(), tokens.email()));
        return getTenantSummary(tokens.tenantId());
    }

    @Transactional
    public TenantSummaryView updateTenantStatus(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String status) {
        TenantReadPort.TenantSummary existing = tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        String prev = existing.status();
        TenantReadPort.TenantSummary updated = tenantReadPort.updateStatus(tenantId, status);
        platformAuditRecorder.record(PlatformAuditEntry.tenantStatusChanged(actor, tenantId, existing.slug(), prev, updated.status()));
        return getTenantSummary(tenantId);
    }

    @Transactional
    public TenantSummaryView changeTenantPlan(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId, String planCode) {
        TenantReadPort.TenantSummary existing = tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        entitlementAdminPort.changeTenantPlan(tenantId, planCode);
        platformAuditRecorder.record(PlatformAuditEntry.tenantPlanChanged(actor, tenantId, existing.slug(), planCode.trim().toUpperCase()));
        return getTenantSummary(tenantId);
    }

    @Transactional(readOnly = true)
    public List<EntitlementFacade.EffectiveFeature> listTenantFeatures(UUID tenantId) {
        tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        return List.copyOf(entitlementFacade.getEffectiveForTenant(tenantId).features().values());
    }

    @Transactional
    public void setFeatureOverride(
            JwtTokenService.PlatformUserPrincipal actor,
            UUID tenantId,
            String featureKey,
            Boolean enabled,
            Long limitValue,
            String reason
    ) {
        TenantReadPort.TenantSummary existing = tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        entitlementAdminPort.setFeatureOverride(tenantId, featureKey, enabled, limitValue, reason);
        platformAuditRecorder.record(PlatformAuditEntry.featureOverrideSet(
                actor, tenantId, existing.slug(), featureKey.trim().toUpperCase(), enabled, limitValue, reason
        ));
    }

    @Transactional(readOnly = true)
    public List<EntitlementAdminPort.PlanView> listPlans() {
        return entitlementAdminPort.listPlans();
    }

    @Transactional
    public EntitlementAdminPort.PlanView updatePlanFeature(
            JwtTokenService.PlatformUserPrincipal actor,
            UUID planId,
            String featureKey,
            boolean enabled,
            Long limitValue
    ) {
        EntitlementAdminPort.PlanView updated = entitlementAdminPort.updatePlanFeature(planId, featureKey, enabled, limitValue);
        platformAuditRecorder.record(PlatformAuditEntry.planFeatureUpdated(
                actor, planId, updated.code(), featureKey.trim().toUpperCase(), enabled, limitValue
        ));
        return updated;
    }

    public TenantUsageSnapshot captureUsageSnapshot(JwtTokenService.PlatformUserPrincipal actor, UUID tenantId) {
        TenantReadPort.TenantSummary tenant = tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        LocalDate today = LocalDate.now();
        long usersCount = tenantReadPort.countUsersForTenant(tenantId);

        long[] counts = new long[3];
        TenantContext.runAs(tenantId, () -> {
            counts[0] = catalogReadPort.countParts();
            counts[1] = stockReadPort.countLocations();
            counts[2] = stockReadPort.countStockItems();
        });

        TenantUsageSnapshot snap = usageSnapshotRepository.findByTenantIdAndSnapshotDate(tenantId, today)
                .orElseGet(() -> {
                    TenantUsageSnapshot s = new TenantUsageSnapshot();
                    s.setTenantId(tenantId);
                    s.setSnapshotDate(today);
                    return s;
                });
        snap.setPartsCount(counts[0]);
        snap.setLocationsCount(counts[1]);
        snap.setUsersCount(usersCount);
        snap.setStockItemsCount(counts[2]);
        TenantUsageSnapshot saved = usageSnapshotRepository.saveAndFlush(snap);
        platformAuditRecorder.recordInNewTransaction(
                PlatformAuditEntry.usageSnapshotCaptured(actor, tenantId, tenant.slug(), counts[0], counts[1])
        );
        return saved;
    }

    @Transactional(readOnly = true)
    public Page<TenantUsageSnapshot> listUsageSnapshots(UUID tenantId, Pageable pageable) {
        return usageSnapshotRepository.findByTenantIdOrderBySnapshotDateDesc(tenantId, pageable);
    }

    @Transactional
    public SupportSessionResponse startSupportSession(
            JwtTokenService.PlatformUserPrincipal actor,
            UUID tenantId,
            String reason
    ) {
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Support reason is required");
        }
        TenantReadPort.TenantSummary tenant = tenantReadPort.findById(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Tenant not found"));
        TenantReadPort.ActiveUserSummary targetUser = tenantReadPort.findFirstActiveUser(tenantId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Tenant has no active users"));

        SupportSession session = new SupportSession();
        session.setPlatformUserId(actor.userId());
        session.setTargetTenantId(tenantId);
        session.setReason(reason.trim());
        session.setExpiresAt(Instant.now().plusSeconds(30 * 60));
        SupportSession saved = supportSessionRepository.saveAndFlush(session);

        String impersonationToken = jwtTokenService.createSupportAccessToken(
                targetUser.id(),
                tenantId,
                targetUser.email(),
                targetUser.fullName() + " [Support: " + actor.email() + "]",
                Set.of("ADMIN:VIEW", "PART:VIEW", "STOCK:VIEW", "ORDER:VIEW", "BUILD:VIEW", "COMPANY:VIEW"),
                saved.getId(),
                actor.userId(),
                actor.email(),
                saved.getExpiresAt()
        );

        AuditContext.Snapshot currentCtx = AuditContext.capture();
        AuditContext.Snapshot snap = new AuditContext.Snapshot(
                ActorType.PLATFORM_SUPPORT,
                actor.userId(),
                actor.email(),
                saved.getId(),
                currentCtx.requestId(),
                currentCtx.ip(),
                currentCtx.userAgent(),
                AuditSource.PLATFORM_SUPPORT,
                saved.getId().toString()
        );
        AuditContext.runWith(snap, () -> auditRecorder.recordInNewTransactionForTenant(
                tenantId,
                IdentityAuditEntry.startSupportSession(new SupportSessionSnapshot(
                        saved.getId(), actor.userId(), actor.email(), tenantId, tenant.slug(),
                        saved.getExpiresAt(), reason.trim()
                ))
        ));

        platformAuditRecorder.record(PlatformAuditEntry.supportSessionStarted(
                actor, tenantId, tenant.slug(), saved.getId(), reason.trim()
        ));
        return new SupportSessionResponse(saved.getId(), tenantId, tenant.slug(), impersonationToken, saved.getExpiresAt(), saved.getReason());
    }

    @Transactional(readOnly = true)
    public Page<OutboxEvent> listDeadLetterOutbox(Pageable pageable) {
        return outboxEventRepository.findByStatusNotOrderByCreatedAtDesc("PUBLISHED", pageable);
    }

    @Transactional
    public OutboxEvent retryOutboxEvent(JwtTokenService.PlatformUserPrincipal actor, UUID eventId) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Outbox event not found"));
        event.setStatus("PENDING");
        event.setNextAttemptAt(Instant.now());
        OutboxEvent saved = outboxEventRepository.saveAndFlush(event);
        platformAuditRecorder.record(PlatformAuditEntry.outboxRetried(actor, eventId, event.getEventType()));
        return saved;
    }
}
