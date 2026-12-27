-- Sales Appointments module + dedicated APPOINTMENTS plan feature toggle

CREATE TABLE appointments (
    id              UUID PRIMARY KEY,
    tenant_id       UUID NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    reference       VARCHAR(64) NOT NULL,
    customer_id     UUID NOT NULL,
    service_title   VARCHAR(255) NOT NULL,
    part_id         UUID NULL,
    sales_order_id  UUID NULL,
    scheduled_at    TIMESTAMPTZ NOT NULL,
    duration_mins   INT NOT NULL DEFAULT 60 CHECK (duration_mins > 0),
    assigned_lead   VARCHAR(150),
    location        VARCHAR(150),
    status          VARCHAR(24) NOT NULL DEFAULT 'SCHEDULED'
                        CHECK (status IN ('SCHEDULED', 'ARRIVED', 'COMPLETED', 'CANCELLED')),
    arrived_at      TIMESTAMPTZ NULL,
    completed_at    TIMESTAMPTZ NULL,
    notes           VARCHAR(2000),
    metadata        JSONB NOT NULL DEFAULT '{}'::jsonb,
    version         BIGINT NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by      UUID,
    updated_by      UUID,
    CONSTRAINT uq_appointments_tenant_id UNIQUE (tenant_id, id),
    CONSTRAINT uq_appointments_tenant_ref UNIQUE (tenant_id, reference),
    CONSTRAINT fk_appointments_customer
        FOREIGN KEY (tenant_id, customer_id) REFERENCES companies(tenant_id, id),
    CONSTRAINT fk_appointments_part
        FOREIGN KEY (tenant_id, part_id) REFERENCES parts(tenant_id, id) ON DELETE SET NULL,
    CONSTRAINT fk_appointments_sales_order
        FOREIGN KEY (tenant_id, sales_order_id) REFERENCES sales_orders(tenant_id, id) ON DELETE SET NULL
);

CREATE INDEX idx_appointments_tenant_scheduled_at ON appointments(tenant_id, scheduled_at);
CREATE INDEX idx_appointments_tenant_status ON appointments(tenant_id, status);
CREATE INDEX idx_appointments_tenant_customer ON appointments(tenant_id, customer_id);

-- Backfill APPOINTMENTS feature flag into existing plans (enabled on TRIAL/PRO/ENTERPRISE when SALES is enabled; FALSE on STARTER)
INSERT INTO plan_features (id, plan_id, feature_key, enabled, limit_value)
SELECT
    gen_random_uuid(),
    p.id,
    'APPOINTMENTS',
    CASE
        WHEN p.code IN ('TRIAL', 'PRO', 'ENTERPRISE')
             AND EXISTS (
                 SELECT 1 FROM plan_features pf_sales
                 WHERE pf_sales.plan_id = p.id
                   AND pf_sales.feature_key = 'SALES'
                   AND pf_sales.enabled = TRUE
             )
        THEN TRUE
        ELSE FALSE
    END,
    NULL
FROM plans p
WHERE NOT EXISTS (
    SELECT 1 FROM plan_features pf
    WHERE pf.plan_id = p.id
      AND pf.feature_key = 'APPOINTMENTS'
);
