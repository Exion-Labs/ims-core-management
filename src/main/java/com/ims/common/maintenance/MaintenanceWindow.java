package com.ims.common.maintenance;

import com.ims.common.GlobalEntity;
import com.ims.common.UuidV7;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@GlobalEntity
@Table(name = "maintenance_windows")
public class MaintenanceWindow {

    public enum Status { SCHEDULED, ACTIVE, COMPLETED, CANCELED }

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    @Column(nullable = false, length = 500)
    private String message;

    @Column(name = "announce_from", nullable = false)
    private Instant announceFrom;

    @Column(name = "planned_start_at", nullable = false)
    private Instant plannedStartAt;

    @Column(name = "planned_end_at", nullable = false)
    private Instant plannedEndAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "test_tenant_id")
    private UUID testTenantId;

    @Version
    private long version;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected MaintenanceWindow() {
    }

    public static MaintenanceWindow schedule(
            String message, Instant announceFrom, Instant plannedStartAt, Instant plannedEndAt,
            UUID testTenantId, UUID createdBy, Instant now) {
        MaintenanceWindow window = new MaintenanceWindow();
        window.id = UuidV7.generate();
        window.status = Status.SCHEDULED;
        window.createdBy = createdBy;
        window.createdAt = now;
        window.change(message, announceFrom, plannedStartAt, plannedEndAt, testTenantId, now);
        return window;
    }

    public void change(
            String message, Instant announceFrom, Instant plannedStartAt, Instant plannedEndAt,
            UUID testTenantId, Instant now) {
        this.message = message;
        this.announceFrom = announceFrom;
        this.plannedStartAt = plannedStartAt;
        this.plannedEndAt = plannedEndAt;
        this.testTenantId = testTenantId;
        this.updatedAt = now;
    }

    public void start(Instant now) {
        this.status = Status.ACTIVE;
        this.startedAt = now;
        this.updatedAt = now;
    }

    public void end(Instant now) {
        this.status = Status.COMPLETED;
        this.endedAt = now;
        this.updatedAt = now;
    }

    public void cancel(Instant now) {
        this.status = Status.CANCELED;
        this.updatedAt = now;
    }

    public UUID getId() { return id; }
    public Status getStatus() { return status; }
    public String getMessage() { return message; }
    public Instant getAnnounceFrom() { return announceFrom; }
    public Instant getPlannedStartAt() { return plannedStartAt; }
    public Instant getPlannedEndAt() { return plannedEndAt; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }
    public UUID getTestTenantId() { return testTenantId; }
    public long getVersion() { return version; }
    public UUID getCreatedBy() { return createdBy; }
}
