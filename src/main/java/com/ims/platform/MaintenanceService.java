package com.ims.platform;

import com.ims.common.maintenance.MaintenanceState;
import com.ims.common.maintenance.MaintenanceWindow;
import com.ims.common.maintenance.MaintenanceWindowRepository;
import com.ims.config.security.JwtTokenService;
import com.ims.identity.spi.TenantReadPort;
import com.ims.shared.exception.BusinessRuleException;
import com.ims.shared.exception.ConflictException;
import com.ims.shared.exception.ResourceNotFoundException;
import com.ims.shared.exception.ValidationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class MaintenanceService {

    private static final int HISTORY_SIZE = 20;
    private static final int MAX_MESSAGE_LENGTH = 500;

    public record WindowDetails(
            String message, Instant announceFrom, Instant plannedStartAt, Instant plannedEndAt, UUID testTenantId) {}

    public record WindowView(
            UUID id, String status, String message, Instant announceFrom, Instant plannedStartAt,
            Instant plannedEndAt, Instant startedAt, Instant endedAt, UUID testTenantId,
            String createdByName, long version) {}

    public record Overview(WindowView current, int writesInProgress, List<WindowView> history) {}

    private final MaintenanceWindowRepository repository;
    private final PlatformUserRepository platformUserRepository;
    private final TenantReadPort tenantReadPort;
    private final PlatformAuditRecorder auditRecorder;
    private final MaintenanceState state;

    public MaintenanceService(
            MaintenanceWindowRepository repository,
            PlatformUserRepository platformUserRepository,
            TenantReadPort tenantReadPort,
            PlatformAuditRecorder auditRecorder,
            MaintenanceState state
    ) {
        this.repository = repository;
        this.platformUserRepository = platformUserRepository;
        this.tenantReadPort = tenantReadPort;
        this.auditRecorder = auditRecorder;
        this.state = state;
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        List<MaintenanceWindow> history = repository.findByStatusInOrderByPlannedStartAtDesc(
                List.of(MaintenanceWindow.Status.COMPLETED, MaintenanceWindow.Status.CANCELED),
                PageRequest.of(0, HISTORY_SIZE));
        MaintenanceWindow current = repository.findFirstByStatusIn(
                List.of(MaintenanceWindow.Status.SCHEDULED, MaintenanceWindow.Status.ACTIVE)).orElse(null);

        List<MaintenanceWindow> all = new java.util.ArrayList<>(history);
        if (current != null) {
            all.add(current);
        }
        Map<UUID, String> names = platformUserRepository
                .findAllById(all.stream().map(MaintenanceWindow::getCreatedBy).distinct().toList())
                .stream()
                .collect(Collectors.toMap(PlatformUser::getId, PlatformUser::getFullName));

        return new Overview(
                current == null ? null : view(current, names),
                state.writesInProgress(),
                history.stream().map(w -> view(w, names)).toList());
    }

    /** Creates a window. With {@code startNow}, maintenance starts immediately without an announcement. */
    @Transactional
    public void create(JwtTokenService.PlatformUserPrincipal actor, WindowDetails details, boolean startNow) {
        Instant now = Instant.now();
        if (startNow) {
            details = new WindowDetails(details.message(), now, now, details.plannedEndAt(), details.testTenantId());
        }
        WindowDetails valid = validate(details);
        requireFutureEnd(valid.plannedEndAt(), now);
        if (repository.findFirstByStatusIn(
                List.of(MaintenanceWindow.Status.SCHEDULED, MaintenanceWindow.Status.ACTIVE)).isPresent()) {
            throw new ConflictException("MAINTENANCE_WINDOW_OPEN", "A maintenance window is already open.");
        }
        MaintenanceWindow window = repository.saveAndFlush(MaintenanceWindow.schedule(
                valid.message(), valid.announceFrom(), valid.plannedStartAt(), valid.plannedEndAt(),
                valid.testTenantId(), actor.userId(), now));
        auditRecorder.record(PlatformAuditEntry.maintenance(actor, "MAINTENANCE_SCHEDULED", window.getId(), describe(window)));
        if (startNow) {
            window.start(now);
            auditRecorder.record(PlatformAuditEntry.maintenance(actor, "MAINTENANCE_STARTED", window.getId(), describe(window)));
        }
    }

    @Transactional
    public void update(JwtTokenService.PlatformUserPrincipal actor, UUID id, long version, WindowDetails details) {
        MaintenanceWindow window = require(id, version,
                MaintenanceWindow.Status.SCHEDULED, MaintenanceWindow.Status.ACTIVE);
        WindowDetails valid = validate(details);
        window.change(valid.message(), valid.announceFrom(), valid.plannedStartAt(), valid.plannedEndAt(),
                valid.testTenantId(), Instant.now());
        repository.flush();
        auditRecorder.record(PlatformAuditEntry.maintenance(actor, "MAINTENANCE_UPDATED", id, describe(window)));
    }

    @Transactional
    public void start(JwtTokenService.PlatformUserPrincipal actor, UUID id, long version) {
        MaintenanceWindow window = require(id, version, MaintenanceWindow.Status.SCHEDULED);
        Instant now = Instant.now();
        requireFutureEnd(window.getPlannedEndAt(), now);
        window.start(now);
        repository.flush();
        auditRecorder.record(PlatformAuditEntry.maintenance(actor, "MAINTENANCE_STARTED", id, describe(window)));
    }

    @Transactional
    public void end(JwtTokenService.PlatformUserPrincipal actor, UUID id, long version) {
        MaintenanceWindow window = require(id, version, MaintenanceWindow.Status.ACTIVE);
        window.end(Instant.now());
        repository.flush();
        auditRecorder.record(PlatformAuditEntry.maintenance(actor, "MAINTENANCE_ENDED", id, describe(window)));
    }

    @Transactional
    public void cancel(JwtTokenService.PlatformUserPrincipal actor, UUID id, long version) {
        MaintenanceWindow window = require(id, version, MaintenanceWindow.Status.SCHEDULED);
        window.cancel(Instant.now());
        repository.flush();
        auditRecorder.record(PlatformAuditEntry.maintenance(actor, "MAINTENANCE_CANCELED", id, describe(window)));
    }

    private MaintenanceWindow require(UUID id, long version, MaintenanceWindow.Status... allowed) {
        MaintenanceWindow window = repository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Maintenance window not found"));
        if (window.getVersion() != version) {
            throw new ConflictException("MAINTENANCE_WINDOW_CHANGED",
                    "The window was changed by someone else. Reload and try again.");
        }
        if (!List.of(allowed).contains(window.getStatus())) {
            throw new ConflictException("MAINTENANCE_WINDOW_STATUS",
                    "This action is not available while the window is " + window.getStatus() + ".");
        }
        return window;
    }

    private WindowDetails validate(WindowDetails details) {
        String message = details.message() == null ? "" : details.message().trim();
        if (message.isEmpty() || message.length() > MAX_MESSAGE_LENGTH) {
            throw new ValidationException("MAINTENANCE_MESSAGE_INVALID",
                    "Enter a message of at most " + MAX_MESSAGE_LENGTH + " characters.");
        }
        if (details.plannedStartAt() == null || details.plannedEndAt() == null
                || !details.plannedEndAt().isAfter(details.plannedStartAt())) {
            throw new ValidationException("MAINTENANCE_TIMES_INVALID", "The planned end must be after the planned start.");
        }
        Instant announceFrom = details.announceFrom() == null ? Instant.now() : details.announceFrom();
        if (announceFrom.isAfter(details.plannedStartAt())) {
            throw new ValidationException("MAINTENANCE_TIMES_INVALID",
                    "The announcement must not begin after the planned start.");
        }
        if (details.testTenantId() != null && tenantReadPort.findById(details.testTenantId()).isEmpty()) {
            throw new ValidationException("MAINTENANCE_TEST_TENANT_INVALID", "The test tenant was not found.");
        }
        return new WindowDetails(message, announceFrom, details.plannedStartAt(), details.plannedEndAt(),
                details.testTenantId());
    }

    private static void requireFutureEnd(Instant plannedEndAt, Instant now) {
        if (!plannedEndAt.isAfter(now)) {
            throw new BusinessRuleException("MAINTENANCE_END_PASSED",
                    "The planned end has passed. Choose a new time first.");
        }
    }

    private static Map<String, Object> describe(MaintenanceWindow w) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("status", w.getStatus().name());
        details.put("message", w.getMessage());
        details.put("plannedStartAt", w.getPlannedStartAt().toString());
        details.put("plannedEndAt", w.getPlannedEndAt().toString());
        if (w.getTestTenantId() != null) {
            details.put("testTenantId", w.getTestTenantId().toString());
        }
        return details;
    }

    private static WindowView view(MaintenanceWindow w, Map<UUID, String> names) {
        return new WindowView(w.getId(), w.getStatus().name(), w.getMessage(), w.getAnnounceFrom(),
                w.getPlannedStartAt(), w.getPlannedEndAt(), w.getStartedAt(), w.getEndedAt(),
                w.getTestTenantId(), names.getOrDefault(w.getCreatedBy(), "Unknown"), w.getVersion());
    }
}
