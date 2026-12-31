package com.ims.platform;

import com.ims.common.maintenance.MaintenanceState;
import com.ims.config.security.JwtTokenService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

/** Each action returns the new overview after the in-memory state has been refreshed. */
@RestController
@RequestMapping("/api/platform/v1/maintenance")
public class MaintenanceController {

    public record CreatePayload(
            String message, Instant announceFrom, Instant plannedStartAt, Instant plannedEndAt,
            UUID testTenantId, boolean startNow) {}

    public record UpdatePayload(
            long version, String message, Instant announceFrom, Instant plannedStartAt,
            Instant plannedEndAt, UUID testTenantId) {}

    public record VersionPayload(long version) {}

    private final MaintenanceService service;
    private final MaintenanceState state;

    public MaintenanceController(MaintenanceService service, MaintenanceState state) {
        this.service = service;
        this.state = state;
    }

    @GetMapping
    public MaintenanceService.Overview overview() {
        return service.overview();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public MaintenanceService.Overview create(Authentication auth, @RequestBody CreatePayload p) {
        service.create(principal(auth), new MaintenanceService.WindowDetails(
                p.message(), p.announceFrom(), p.plannedStartAt(), p.plannedEndAt(), p.testTenantId()), p.startNow());
        return refreshed();
    }

    @PatchMapping("/{id}")
    public MaintenanceService.Overview update(
            Authentication auth, @PathVariable UUID id, @RequestBody UpdatePayload p) {
        service.update(principal(auth), id, p.version(), new MaintenanceService.WindowDetails(
                p.message(), p.announceFrom(), p.plannedStartAt(), p.plannedEndAt(), p.testTenantId()));
        return refreshed();
    }

    @PostMapping("/{id}/start")
    public MaintenanceService.Overview start(
            Authentication auth, @PathVariable UUID id, @RequestBody VersionPayload p) {
        service.start(principal(auth), id, p.version());
        return refreshed();
    }

    @PostMapping("/{id}/end")
    public MaintenanceService.Overview end(
            Authentication auth, @PathVariable UUID id, @RequestBody VersionPayload p) {
        service.end(principal(auth), id, p.version());
        return refreshed();
    }

    @PostMapping("/{id}/cancel")
    public MaintenanceService.Overview cancel(
            Authentication auth, @PathVariable UUID id, @RequestBody VersionPayload p) {
        service.cancel(principal(auth), id, p.version());
        return refreshed();
    }

    private MaintenanceService.Overview refreshed() {
        state.refresh();
        return service.overview();
    }

    private static JwtTokenService.PlatformUserPrincipal principal(Authentication auth) {
        return (JwtTokenService.PlatformUserPrincipal) auth.getPrincipal();
    }
}
