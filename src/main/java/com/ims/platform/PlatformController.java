package com.ims.platform;

import com.ims.shared.PaginationUtils;
import com.ims.common.audit.AuditTrailQueryService;
import com.ims.common.idempotency.IdempotencyExempt;
import com.ims.common.outbox.OutboxEvent;
import com.ims.config.security.JwtTokenService;
import com.ims.entitlement.spi.EntitlementAdminPort;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.identity.spi.TenantProvisioningPort;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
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

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/platform/v1")
public class PlatformController {

    public record LoginPayload(String email, String password) {}
    public record StatusPayload(String status) {}
    public record PlanChangePayload(String planCode) {}
    public record FeatureOverridePayload(Boolean enabled, Long limitValue, String reason) {}
    public record PlanFeaturePayload(boolean enabled, Long limitValue) {}
    public record SupportSessionPayload(String reason) {}
    public record CreateTenantPayload(
            @NotBlank @Size(max = 200) String tenantName,
            @NotBlank @Size(min = 2, max = 80) String tenantSlug,
            @NotBlank @Email @Size(max = 255) String adminEmail,
            @NotBlank @Size(max = 200) String adminFullName,
            @NotBlank @Size(min = 8, max = 72) String adminPassword,
            @Size(min = 3, max = 3) String baseCurrency,
            @Size(max = 64) String timezone,
            @Size(max = 32) String planCode,
            @Size(max = 32) String businessVertical,
            @Size(max = 500) String address,
            @Size(max = 80) String phone
    ) {
        public CreateTenantPayload(
                String tenantName,
                String tenantSlug,
                String adminEmail,
                String adminFullName,
                String adminPassword,
                String baseCurrency,
                String timezone,
                String planCode
        ) {
            this(tenantName, tenantSlug, adminEmail, adminFullName, adminPassword, baseCurrency, timezone, planCode, null, null, null);
        }
    }

    private final PlatformService platformService;
    private final PlatformAuditQueryService platformAuditQueryService;

    public PlatformController(
            PlatformService platformService,
            PlatformAuditQueryService platformAuditQueryService
    ) {
        this.platformService = platformService;
        this.platformAuditQueryService = platformAuditQueryService;
    }

    @PostMapping("/auth/login")
    public PlatformService.PlatformLoginResponse login(@RequestBody LoginPayload payload) {
        return platformService.login(payload.email(), payload.password());
    }

    @GetMapping("/tenants")
    public Page<PlatformService.TenantSummaryView> listTenants(
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return platformService.listTenants(q, PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @PostMapping("/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    public PlatformService.TenantSummaryView createTenant(
            Authentication auth,
            @Valid @RequestBody CreateTenantPayload payload
    ) {
        return platformService.createTenant(
                principal(auth),
                new TenantProvisioningPort.ProvisionTenantCommand(
                        payload.tenantName(),
                        payload.tenantSlug(),
                        payload.adminEmail(),
                        payload.adminFullName(),
                        payload.adminPassword(),
                        payload.baseCurrency(),
                        payload.timezone(),
                        payload.planCode() != null && !payload.planCode().isBlank() ? payload.planCode() : "PRO",
                        payload.businessVertical() != null && !payload.businessVertical().isBlank() ? payload.businessVertical() : "TRADE_SPAREPARTS",
                        payload.address(),
                        payload.phone()
                )
        );
    }

    @PatchMapping("/tenants/{tenantId}/status")
    public PlatformService.TenantSummaryView updateStatus(
            Authentication auth,
            @PathVariable UUID tenantId,
            @RequestBody StatusPayload payload
    ) {
        return platformService.updateTenantStatus(principal(auth), tenantId, payload.status());
    }

    @PutMapping("/tenants/{tenantId}/plan")
    public PlatformService.TenantSummaryView changePlan(
            Authentication auth,
            @PathVariable UUID tenantId,
            @RequestBody PlanChangePayload payload
    ) {
        return platformService.changeTenantPlan(principal(auth), tenantId, payload.planCode());
    }

    @GetMapping("/tenants/{tenantId}/features")
    public List<EntitlementFacade.EffectiveFeature> listTenantFeatures(@PathVariable UUID tenantId) {
        return platformService.listTenantFeatures(tenantId);
    }

    @PutMapping("/tenants/{tenantId}/features/{featureKey}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setOverride(
            Authentication auth,
            @PathVariable UUID tenantId,
            @PathVariable String featureKey,
            @RequestBody FeatureOverridePayload payload
    ) {
        platformService.setFeatureOverride(principal(auth), tenantId, featureKey, payload.enabled(), payload.limitValue(), payload.reason());
    }

    @GetMapping("/plans")
    public List<EntitlementAdminPort.PlanView> listPlans() {
        return platformService.listPlans();
    }

    @PutMapping("/plans/{planId}/features/{featureKey}")
    public EntitlementAdminPort.PlanView updatePlanFeature(
            Authentication auth,
            @PathVariable UUID planId,
            @PathVariable String featureKey,
            @RequestBody PlanFeaturePayload payload
    ) {
        return platformService.updatePlanFeature(principal(auth), planId, featureKey, payload.enabled(), payload.limitValue());
    }

    @PostMapping("/tenants/{tenantId}/usage-snapshots")
    public TenantUsageSnapshot captureSnapshot(Authentication auth, @PathVariable UUID tenantId) {
        return platformService.captureUsageSnapshot(principal(auth), tenantId);
    }

    @GetMapping("/tenants/{tenantId}/usage-snapshots")
    public Page<TenantUsageSnapshot> listSnapshots(
            @PathVariable UUID tenantId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "30") int size
    ) {
        return platformService.listUsageSnapshots(tenantId, PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "snapshotDate")));
    }

    @PostMapping("/tenants/{tenantId}/support-sessions")
    public PlatformService.SupportSessionResponse startSupport(
            Authentication auth,
            @PathVariable UUID tenantId,
            @RequestBody SupportSessionPayload payload
    ) {
        return platformService.startSupportSession(principal(auth), tenantId, payload.reason());
    }

    @GetMapping("/outbox")
    public Page<OutboxEvent> listOutbox(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return platformService.listDeadLetterOutbox(PaginationUtils.pageable(page, size, 100, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @PostMapping("/outbox/{eventId}/retry")
    public OutboxEvent retryOutbox(Authentication auth, @PathVariable UUID eventId) {
        return platformService.retryOutboxEvent(principal(auth), eventId);
    }

    @PostMapping("/audit-logs/query")
    @IdempotencyExempt(reason = "Read-only cursor-paged platform audit query exposed via POST")
    public AuditTrailQueryService.CursorPage<PlatformAuditQueryService.PlatformAuditEntryDto> queryAuditLogs(
            @RequestBody(required = false) PlatformAuditQueryService.PlatformAuditQueryRequest request
    ) {
        PlatformAuditQueryService.PlatformAuditQueryRequest effective = request != null
                ? request
                : new PlatformAuditQueryService.PlatformAuditQueryRequest(
                        null, null, null, null, null, null, null, null, null, null
                );
        return platformAuditQueryService.query(effective);
    }

    @GetMapping("/audit-logs/{id}")
    public PlatformAuditQueryService.PlatformAuditEntryDetailDto getAuditLogDetail(@PathVariable UUID id) {
        return platformAuditQueryService.getDetail(id);
    }

    private JwtTokenService.PlatformUserPrincipal principal(Authentication auth) {
        if (auth != null && auth.getPrincipal() instanceof JwtTokenService.PlatformUserPrincipal p) {
            return p;
        }
        return null;
    }
}
