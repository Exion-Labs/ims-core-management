-- Optional Walk-in / Guest Appointment Bookings gated behind Feature.WALK_IN_BOOKINGS (default OFF on all plans)

ALTER TABLE appointments ALTER COLUMN customer_id DROP NOT NULL;

ALTER TABLE appointments ADD COLUMN guest_name VARCHAR(150);
ALTER TABLE appointments ADD COLUMN guest_phone VARCHAR(40);

ALTER TABLE appointments
    ADD CONSTRAINT chk_appointments_customer_or_guest
    CHECK (customer_id IS NOT NULL OR (guest_name IS NOT NULL AND btrim(guest_name) <> ''));

CREATE INDEX idx_appointments_tenant_guest_phone
    ON appointments(tenant_id, guest_phone)
    WHERE guest_phone IS NOT NULL;

-- Backfill WALK_IN_BOOKINGS as FALSE on all existing plans (opt-in per tenant via Platform Console override)
INSERT INTO plan_features (id, plan_id, feature_key, enabled, limit_value)
SELECT
    gen_random_uuid(),
    p.id,
    'WALK_IN_BOOKINGS',
    FALSE,
    NULL
FROM plans p
WHERE NOT EXISTS (
    SELECT 1 FROM plan_features pf
    WHERE pf.plan_id = p.id
      AND pf.feature_key = 'WALK_IN_BOOKINGS'
);
