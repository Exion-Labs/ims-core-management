package com.ims.identity.api;

import com.ims.config.security.TenantUserPrincipal;
import com.ims.identity.application.DashboardService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/v1/dashboards")
public class DashboardController {

    public record SaveDashboardRequest(
            @NotBlank @Size(max = 16) String scope,
            @Size(max = 150) String title,
            List<DashboardService.WidgetInstanceDto> widgets
    ) {}

    public record ResetDashboardRequest(
            @NotBlank @Size(max = 16) String scope,
            @Size(max = 32) String presetCode
    ) {}

    private final DashboardService dashboardService;

    public DashboardController(DashboardService dashboardService) {
        this.dashboardService = dashboardService;
    }

    @GetMapping("/current")
    public DashboardService.ResolvedDashboardResponse getCurrent(Authentication authentication) {
        TenantUserPrincipal principal = (TenantUserPrincipal) authentication.getPrincipal();
        return dashboardService.getCurrentDashboard(principal);
    }

    @PutMapping("/current")
    public DashboardService.ResolvedDashboardResponse saveCurrent(
            Authentication authentication,
            @Valid @RequestBody SaveDashboardRequest request
    ) {
        TenantUserPrincipal principal = (TenantUserPrincipal) authentication.getPrincipal();
        return dashboardService.saveDashboard(
                principal,
                new DashboardService.SaveDashboardCommand(request.scope(), request.title(), request.widgets())
        );
    }

    @PostMapping("/reset")
    public DashboardService.ResolvedDashboardResponse reset(
            Authentication authentication,
            @Valid @RequestBody ResetDashboardRequest request
    ) {
        TenantUserPrincipal principal = (TenantUserPrincipal) authentication.getPrincipal();
        return dashboardService.resetDashboard(
                principal,
                new DashboardService.ResetDashboardCommand(request.scope(), request.presetCode())
        );
    }
}
