package com.ims.identity.application;

import com.ims.common.audit.AuditRecorder;
import com.ims.common.audit.IdentityAuditEntry;
import com.ims.common.audit.snapshot.IdentitySnapshots.DashboardBlueprintSnapshot;
import com.ims.config.security.TenantUserPrincipal;
import com.ims.config.tenant.TenantContext;
import com.ims.entitlement.spi.EntitlementFacade;
import com.ims.identity.domain.model.BusinessVertical;
import com.ims.identity.domain.model.DashboardBlueprint;
import com.ims.identity.domain.model.Permission;
import com.ims.identity.domain.model.Tenant;
import com.ims.identity.domain.service.DashboardWidgetCatalog;
import com.ims.identity.infrastructure.persistence.DashboardBlueprintRepository;
import com.ims.identity.infrastructure.persistence.TenantRepository;
import com.ims.shared.exception.ForbiddenException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class DashboardService {

    public record WidgetLayoutDto(int x, int y, int w, int h) {}

    public record WidgetInstanceDto(
            String id,
            String type,
            WidgetLayoutDto layout,
            Map<String, Object> props
    ) {}

    public record CatalogWidgetMetaDto(
            String type,
            String category,
            String defaultTitle,
            String description,
            int defaultW,
            int defaultH,
            String requiredFeature,
            String requiredPermission
    ) {}

    public record ResolvedDashboardResponse(
            UUID id,
            String scope,
            String presetCode,
            String businessVertical,
            String title,
            boolean hasUserOverride,
            boolean canEditTenantDefault,
            List<WidgetInstanceDto> widgets,
            List<CatalogWidgetMetaDto> availableWidgets
    ) {}

    public record SaveDashboardCommand(
            String scope,
            String title,
            List<WidgetInstanceDto> widgets
    ) {}

    public record ResetDashboardCommand(
            String scope,
            String presetCode
    ) {}

    private final DashboardBlueprintRepository blueprintRepository;
    private final TenantRepository tenantRepository;
    private final EntitlementFacade entitlementFacade;
    private final AuditRecorder auditRecorder;

    public DashboardService(
            DashboardBlueprintRepository blueprintRepository,
            TenantRepository tenantRepository,
            EntitlementFacade entitlementFacade,
            AuditRecorder auditRecorder
    ) {
        this.blueprintRepository = blueprintRepository;
        this.tenantRepository = tenantRepository;
        this.entitlementFacade = entitlementFacade;
        this.auditRecorder = auditRecorder;
    }

    @Transactional
    public ResolvedDashboardResponse getCurrentDashboard(TenantUserPrincipal principal) {
        UUID tenantId = TenantContext.require();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));

        var userOpt = blueprintRepository.findByUserId(principal.userId());
        DashboardBlueprint active = userOpt.orElseGet(() -> getOrCreateTenantDefault(tenant));
        boolean hasUserOverride = userOpt.isPresent();

        EntitlementFacade.EffectiveEntitlements entitlements = entitlementFacade.getEffectiveForCurrentTenant();
        Set<String> permissions = principal.permissions();

        List<WidgetInstanceDto> visibleWidgets = new ArrayList<>();
        for (Map<String, Object> raw : active.getWidgets()) {
            WidgetInstanceDto dto = fromMap(raw);
            if (dto == null) {
                continue;
            }
            var metaOpt = DashboardWidgetCatalog.find(dto.type());
            if (metaOpt.isEmpty()) {
                continue;
            }
            if (isAllowed(metaOpt.get(), entitlements, permissions)) {
                visibleWidgets.add(dto);
            }
        }

        List<CatalogWidgetMetaDto> available = new ArrayList<>();
        for (DashboardWidgetCatalog.WidgetMeta meta : DashboardWidgetCatalog.ALL_WIDGETS) {
            if (isAllowed(meta, entitlements, permissions)) {
                available.add(new CatalogWidgetMetaDto(
                        meta.type(),
                        meta.category(),
                        meta.defaultTitle(),
                        meta.description(),
                        meta.defaultW(),
                        meta.defaultH(),
                        meta.requiredFeature() != null ? meta.requiredFeature().name() : null,
                        meta.requiredPermission()
                ));
            }
        }

        boolean canEditTenant = permissions.contains(Permission.ADMIN_UPDATE.getCode());
        return new ResolvedDashboardResponse(
                active.getId(),
                hasUserOverride ? "USER" : "TENANT",
                active.getPresetCode(),
                tenant.getBusinessVertical(),
                active.getTitle(),
                hasUserOverride,
                canEditTenant,
                visibleWidgets,
                available
        );
    }

    @Transactional
    public ResolvedDashboardResponse saveDashboard(TenantUserPrincipal principal, SaveDashboardCommand cmd) {
        UUID tenantId = TenantContext.require();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));

        String scope = normalizeScope(cmd.scope());
        Set<String> permissions = principal.permissions();
        if ("TENANT".equals(scope) && !permissions.contains(Permission.ADMIN_UPDATE.getCode())) {
            throw new ForbiddenException("ADMIN:UPDATE permission is required to edit the organization default dashboard");
        }

        EntitlementFacade.EffectiveEntitlements entitlements = entitlementFacade.getEffectiveForCurrentTenant();
        List<WidgetInstanceDto> incoming = cmd.widgets() != null ? cmd.widgets() : List.of();
        List<Map<String, Object>> validated = new ArrayList<>(incoming.size());

        for (WidgetInstanceDto w : incoming) {
            DashboardWidgetCatalog.WidgetMeta meta = DashboardWidgetCatalog.find(w.type())
                    .orElseThrow(() -> new ValidationException("Unknown dashboard widget type: " + w.type()));
            if (!isAllowed(meta, entitlements, permissions)) {
                throw new ForbiddenException("You do not have permission or entitlement for widget: " + w.type());
            }
            WidgetLayoutDto layout = w.layout() != null
                    ? w.layout()
                    : new WidgetLayoutDto(0, 0, meta.defaultW(), meta.defaultH());
            if (layout.w() < 1 || layout.w() > 12 || layout.h() < 1 || layout.h() > 6) {
                throw new ValidationException("Invalid layout dimensions for widget: " + w.type());
            }
            String id = (w.id() != null && !w.id().isBlank()) ? w.id().trim() : "w-" + UUID.randomUUID().toString().substring(0, 8);
            validated.add(DashboardBlueprint.widgetMap(
                    id, meta.type(), Math.max(0, layout.x()), Math.max(0, layout.y()),
                    layout.w(), layout.h(), w.props()
            ));
        }

        String title = (cmd.title() != null && !cmd.title().isBlank())
                ? cmd.title().trim()
                : DashboardWidgetCatalog.defaultTitleFor(BusinessVertical.fromString(tenant.getBusinessVertical()));

        if ("TENANT".equals(scope)) {
            DashboardBlueprint existing = blueprintRepository.findByUserIdIsNull().orElse(null);
            DashboardBlueprintSnapshot before = existing != null ? toSnapshot(existing) : null;
            DashboardBlueprint target = existing != null ? existing : new DashboardBlueprint();
            target.setUserId(null);
            target.setPresetCode("CUSTOM");
            target.setTitle(title);
            target.setWidgets(validated);
            DashboardBlueprint saved = blueprintRepository.saveAndFlush(target);
            auditRecorder.record(IdentityAuditEntry.saveDashboardBlueprint(before, toSnapshot(saved)));
        } else {
            DashboardBlueprint existing = blueprintRepository.findByUserId(principal.userId()).orElse(null);
            DashboardBlueprint target = existing != null ? existing : new DashboardBlueprint();
            target.setUserId(principal.userId());
            target.setPresetCode("CUSTOM");
            target.setTitle(title);
            target.setWidgets(validated);
            blueprintRepository.saveAndFlush(target);
        }

        return getCurrentDashboard(principal);
    }

    @Transactional
    public ResolvedDashboardResponse resetDashboard(TenantUserPrincipal principal, ResetDashboardCommand cmd) {
        UUID tenantId = TenantContext.require();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant not found"));

        String scope = normalizeScope(cmd.scope());
        if ("USER".equals(scope)) {
            blueprintRepository.findByUserId(principal.userId()).ifPresent(blueprintRepository::delete);
        } else {
            if (!principal.permissions().contains(Permission.ADMIN_UPDATE.getCode())) {
                throw new ForbiddenException("ADMIN:UPDATE permission is required to reset the organization default dashboard");
            }
            BusinessVertical preset = (cmd.presetCode() != null && !cmd.presetCode().isBlank())
                    ? BusinessVertical.fromString(cmd.presetCode())
                    : BusinessVertical.fromString(tenant.getBusinessVertical());
            applyTenantPreset(preset);
        }
        return getCurrentDashboard(principal);
    }

    @Transactional
    public void seedTenantDefaultBlueprint(BusinessVertical vertical) {
        if (blueprintRepository.findByUserIdIsNull().isPresent()) {
            return;
        }
        DashboardBlueprint bp = new DashboardBlueprint();
        bp.setUserId(null);
        bp.setPresetCode(vertical.name());
        bp.setTitle(DashboardWidgetCatalog.defaultTitleFor(vertical));
        bp.setWidgets(DashboardWidgetCatalog.defaultWidgetsFor(vertical));
        blueprintRepository.saveAndFlush(bp);
    }

    @Transactional
    public void applyTenantPreset(BusinessVertical vertical) {
        DashboardBlueprint existing = blueprintRepository.findByUserIdIsNull().orElse(null);
        DashboardBlueprintSnapshot before = existing != null ? toSnapshot(existing) : null;
        DashboardBlueprint target = existing != null ? existing : new DashboardBlueprint();
        target.setUserId(null);
        target.setPresetCode(vertical.name());
        target.setTitle(DashboardWidgetCatalog.defaultTitleFor(vertical));
        target.setWidgets(DashboardWidgetCatalog.defaultWidgetsFor(vertical));
        DashboardBlueprint saved = blueprintRepository.saveAndFlush(target);
        auditRecorder.record(IdentityAuditEntry.resetDashboardBlueprint(before, toSnapshot(saved)));
    }

    private DashboardBlueprint getOrCreateTenantDefault(Tenant tenant) {
        return blueprintRepository.findByUserIdIsNull().orElseGet(() -> {
            BusinessVertical vertical = BusinessVertical.fromString(tenant.getBusinessVertical());
            DashboardBlueprint bp = new DashboardBlueprint();
            bp.setUserId(null);
            bp.setPresetCode(vertical.name());
            bp.setTitle(DashboardWidgetCatalog.defaultTitleFor(vertical));
            bp.setWidgets(DashboardWidgetCatalog.defaultWidgetsFor(vertical));
            return blueprintRepository.saveAndFlush(bp);
        });
    }

    private static boolean isAllowed(
            DashboardWidgetCatalog.WidgetMeta meta,
            EntitlementFacade.EffectiveEntitlements entitlements,
            Set<String> permissions
    ) {
        if (meta.requiredFeature() != null && !entitlements.isEnabled(meta.requiredFeature())) {
            return false;
        }
        if (meta.requiredPermission() != null && !permissions.contains(meta.requiredPermission())) {
            return false;
        }
        return true;
    }

    private static String normalizeScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return "USER";
        }
        String normalized = scope.trim().toUpperCase(Locale.ROOT);
        if (!"USER".equals(normalized) && !"TENANT".equals(normalized)) {
            throw new ValidationException("Invalid scope: " + scope + ". Expected USER or TENANT.");
        }
        return normalized;
    }

    @SuppressWarnings("unchecked")
    private static WidgetInstanceDto fromMap(Map<String, Object> raw) {
        if (raw == null) return null;
        Object typeObj = raw.get("type");
        if (!(typeObj instanceof String type) || type.isBlank()) return null;
        String id = raw.get("id") instanceof String s && !s.isBlank() ? s : "w-" + type;

        int x = 0, y = 0, w = 3, h = 1;
        if (raw.get("layout") instanceof Map<?, ?> lm) {
            x = toInt(lm.get("x"), 0);
            y = toInt(lm.get("y"), 0);
            w = toInt(lm.get("w"), 3);
            h = toInt(lm.get("h"), 1);
        }
        Map<String, Object> props = new LinkedHashMap<>();
        if (raw.get("props") instanceof Map<?, ?> pm) {
            for (Map.Entry<?, ?> e : pm.entrySet()) {
                if (e.getKey() != null) {
                    props.put(e.getKey().toString(), e.getValue());
                }
            }
        }
        return new WidgetInstanceDto(id, type, new WidgetLayoutDto(x, y, w, h), props);
    }

    private static int toInt(Object val, int fallback) {
        if (val instanceof Number n) return n.intValue();
        if (val instanceof String s) {
            try { return Integer.parseInt(s); } catch (NumberFormatException ignored) {}
        }
        return fallback;
    }

    private static DashboardBlueprintSnapshot toSnapshot(DashboardBlueprint bp) {
        return new DashboardBlueprintSnapshot(
                bp.getId(),
                bp.getUserId(),
                bp.getPresetCode(),
                bp.getTitle(),
                bp.getWidgets() != null ? bp.getWidgets().size() : 0
        );
    }
}
