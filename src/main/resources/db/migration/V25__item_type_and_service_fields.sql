-- Story 12, Phase 1: explicit GOODS / SERVICE item types.
-- parts.virtual is kept for API compatibility and always equals (item_type = 'SERVICE').

ALTER TABLE parts
    ADD COLUMN item_type VARCHAR(16) NOT NULL DEFAULT 'GOODS',
    ADD COLUMN service_duration_mins INT NULL,
    ADD COLUMN service_buffer_mins INT NOT NULL DEFAULT 0;

UPDATE parts
SET item_type = 'SERVICE',
    purchaseable = FALSE,
    trackable = FALSE,
    component = FALSE,
    minimum_stock = 0
WHERE virtual = TRUE;

ALTER TABLE parts
    ADD CONSTRAINT chk_parts_item_type CHECK (item_type IN ('GOODS', 'SERVICE')),
    ADD CONSTRAINT chk_parts_type_virtual CHECK (virtual = (item_type = 'SERVICE')),
    ADD CONSTRAINT chk_parts_service_flags CHECK (
        item_type = 'GOODS'
        OR (NOT purchaseable AND NOT trackable AND NOT component AND minimum_stock = 0)
    ),
    ADD CONSTRAINT chk_parts_service_time CHECK (
        (service_duration_mins IS NULL OR service_duration_mins BETWEEN 5 AND 1440)
        AND service_buffer_mins BETWEEN 0 AND 240
        AND (item_type = 'SERVICE' OR (service_duration_mins IS NULL AND service_buffer_mins = 0))
    );

CREATE INDEX idx_parts_tenant_item_type ON parts (tenant_id, item_type, active);
