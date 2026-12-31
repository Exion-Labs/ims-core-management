-- Story 12, Phase 2: an appointment holds a list of booked services.
-- Name, duration and price are snapshots, so later catalog changes do not alter existing bookings.

CREATE TABLE appointment_services (
    id              UUID PRIMARY KEY,
    tenant_id       UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    appointment_id  UUID NOT NULL,
    part_id         UUID NOT NULL,
    service_name    VARCHAR(200) NOT NULL,
    duration_mins   INT NOT NULL CHECK (duration_mins BETWEEN 5 AND 1440),
    buffer_mins     INT NOT NULL DEFAULT 0 CHECK (buffer_mins BETWEEN 0 AND 240),
    unit_price      NUMERIC(19, 6) NULL CHECK (unit_price >= 0),
    position        INT NOT NULL,
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by      UUID,
    updated_by      UUID,
    CONSTRAINT uq_appointment_services_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT fk_appointment_services_appointment
        FOREIGN KEY (tenant_id, appointment_id) REFERENCES appointments(tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_appointment_services_part
        FOREIGN KEY (tenant_id, part_id) REFERENCES parts(tenant_id, id)
);

CREATE INDEX idx_appointment_services_appointment ON appointment_services(tenant_id, appointment_id);
CREATE INDEX idx_appointment_services_part ON appointment_services(tenant_id, part_id);

-- Appointments that already point at a service become a one-service booking. The price was never recorded.
INSERT INTO appointment_services
    (id, tenant_id, appointment_id, part_id, service_name, duration_mins, buffer_mins, unit_price, position)
SELECT gen_random_uuid(), a.tenant_id, a.id, p.id, p.name,
       LEAST(GREATEST(a.duration_mins, 5), 1440), 0, NULL, 0
FROM appointments a
JOIN parts p ON p.tenant_id = a.tenant_id AND p.id = a.part_id
WHERE p.item_type = 'SERVICE';
