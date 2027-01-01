package com.ims.common.maintenance;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * In-memory copy of the open maintenance window, so that request handling never queries the database.
 * It is loaded during bean initialization, before the web server accepts requests, and refreshed after
 * operator actions and every few seconds (second instance, manual database change).
 */
@Component
public class MaintenanceState {

    private static final Logger log = LoggerFactory.getLogger(MaintenanceState.class);
    private static final Duration MIN_RETRY_AFTER = Duration.ofSeconds(60);
    private static final List<MaintenanceWindow.Status> OPEN =
            List.of(MaintenanceWindow.Status.SCHEDULED, MaintenanceWindow.Status.ACTIVE);

    public enum Phase { NONE, ANNOUNCED, ACTIVE }

    /** Public view of the current state. It must not reveal the test tenant. */
    public record PublicStatus(
            Phase phase, String message, Instant plannedStartAt, Instant plannedEndAt, Instant serverTime) {}

    private record Window(
            boolean active, String message, Instant announceFrom,
            Instant plannedStartAt, Instant plannedEndAt, UUID testTenantId) {}

    private final MaintenanceWindowRepository repository;
    private final AtomicInteger writesInProgress = new AtomicInteger();
    // Not "synchronized": on Java 21 that pins the carrier thread while a virtual thread waits for the database.
    private final ReentrantLock refreshLock = new ReentrantLock();
    private volatile Window window;

    public MaintenanceState(MaintenanceWindowRepository repository) {
        this.repository = repository;
        // A failure here stops startup: serving requests without knowing the state would be unsafe.
        this.window = load();
    }

    @Scheduled(fixedDelayString = "${ims.maintenance.refresh-interval-ms:5000}")
    public void refreshPeriodically() {
        try {
            refresh();
        } catch (RuntimeException e) {
            log.warn("Could not refresh the maintenance state; keeping the last known state: {}", e.getMessage());
        }
    }

    public void refresh() {
        refreshLock.lock();
        try {
            this.window = load();
        } finally {
            refreshLock.unlock();
        }
    }

    public boolean isActive() {
        Window current = window;
        return current != null && current.active();
    }

    /** Whether requests of this tenant must be rejected. The tenant is null for unauthenticated requests. */
    public boolean blocks(UUID tenantId) {
        Window current = window;
        return current != null && current.active()
                && (tenantId == null || !tenantId.equals(current.testTenantId()));
    }

    public long retryAfterSeconds() {
        Window current = window;
        if (current == null) {
            return MIN_RETRY_AFTER.toSeconds();
        }
        long untilEnd = Duration.between(Instant.now(), current.plannedEndAt()).toSeconds();
        return Math.max(untilEnd, MIN_RETRY_AFTER.toSeconds());
    }

    public PublicStatus publicStatus() {
        Window current = window;
        Instant now = Instant.now();
        Phase phase = Phase.NONE;
        if (current != null) {
            if (current.active()) {
                phase = Phase.ACTIVE;
            } else if (!now.isBefore(current.announceFrom()) && now.isBefore(current.plannedEndAt())) {
                phase = Phase.ANNOUNCED;
            }
        }
        if (phase == Phase.NONE) {
            return new PublicStatus(phase, null, null, null, now);
        }
        return new PublicStatus(phase, current.message(), current.plannedStartAt(), current.plannedEndAt(), now);
    }

    public int writesInProgress() {
        return writesInProgress.get();
    }

    void writeStarted() {
        writesInProgress.incrementAndGet();
    }

    void writeFinished() {
        writesInProgress.decrementAndGet();
    }

    private Window load() {
        return repository.findFirstByStatusIn(OPEN)
                .map(w -> new Window(w.getStatus() == MaintenanceWindow.Status.ACTIVE, w.getMessage(),
                        w.getAnnounceFrom(), w.getPlannedStartAt(), w.getPlannedEndAt(), w.getTestTenantId()))
                .orElse(null);
    }
}
