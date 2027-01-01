-- Platform-wide maintenance windows. Global table: it has no tenant discriminator.
CREATE TABLE maintenance_windows (
    id               UUID PRIMARY KEY,
    status           VARCHAR(16)  NOT NULL
                     CHECK (status IN ('SCHEDULED', 'ACTIVE', 'COMPLETED', 'CANCELED')),
    message          VARCHAR(500) NOT NULL,
    announce_from    TIMESTAMPTZ  NOT NULL,
    planned_start_at TIMESTAMPTZ  NOT NULL,
    planned_end_at   TIMESTAMPTZ  NOT NULL,
    started_at       TIMESTAMPTZ,
    ended_at         TIMESTAMPTZ,
    test_tenant_id   UUID REFERENCES tenants(id),
    version          BIGINT       NOT NULL DEFAULT 0,
    created_by       UUID         NOT NULL REFERENCES platform_users(id),
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK (planned_end_at > planned_start_at)
);

-- At most one open window.
CREATE UNIQUE INDEX uq_maintenance_windows_open
    ON maintenance_windows ((true)) WHERE status IN ('SCHEDULED', 'ACTIVE');
