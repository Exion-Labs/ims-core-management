-- Story 6: Standardize internal SKUs to ^[A-Z]{1,3}-[0-9]{3}$, uppercase supplier SKUs,
-- and add case-insensitive custom_barcode indexes.

-- 1. Normalize parts.revision to UPPER(TRIM(revision)) safely (handling rare case-only revision collisions)
DO $$
DECLARE
    rec RECORD;
    cand_rev VARCHAR(32);
    suffix_num INT;
BEGIN
    FOR rec IN
        SELECT id, tenant_id, ipn, revision
        FROM parts
        WHERE revision <> UPPER(TRIM(revision))
        ORDER BY created_at ASC, id ASC
    LOOP
        cand_rev := LEFT(UPPER(TRIM(rec.revision)), 32);
        IF cand_rev = '' THEN
            cand_rev := 'A';
        END IF;

        IF EXISTS (
            SELECT 1 FROM parts p
            WHERE p.tenant_id = rec.tenant_id
              AND p.ipn = rec.ipn
              AND p.revision = cand_rev
              AND p.id <> rec.id
        ) THEN
            suffix_num := 2;
            WHILE EXISTS (
                SELECT 1 FROM parts p
                WHERE p.tenant_id = rec.tenant_id
                  AND p.ipn = rec.ipn
                  AND p.revision = LEFT(cand_rev, 24) || '-' || suffix_num::TEXT
                  AND p.id <> rec.id
            ) LOOP
                suffix_num := suffix_num + 1;
            END LOOP;
            cand_rev := LEFT(cand_rev, 24) || '-' || suffix_num::TEXT;
        END IF;

        UPDATE parts
        SET revision = cand_rev
        WHERE id = rec.id;
    END LOOP;
END $$;

-- 2. Normalize parts.ipn to ^[A-Z]{1,3}-[0-9]{3}$ (collision-safe, preserving legacyIpn in metadata)
DO $$
DECLARE
    rec RECORD;
    norm_ipn TEXT;
    prefix TEXT;
    pref_digits TEXT;
    candidate TEXT;
    num INT;
    alt_idx INT;
    alt_prefixes TEXT[] := ARRAY['SKX', 'SKY', 'SKZ', 'SKA', 'SKB', 'SKC', 'SKD', 'SKE'];
BEGIN
    -- Pass 1: Rows that already match ^[A-Z]{1,3}-[0-9]{3}$ after UPPER(TRIM(ipn))
    FOR rec IN
        SELECT id, tenant_id, ipn, revision, metadata
        FROM parts
        WHERE ipn !~ '^[A-Z]{1,3}-[0-9]{3}$'
          AND UPPER(TRIM(ipn)) ~ '^[A-Z]{1,3}-[0-9]{3}$'
        ORDER BY created_at ASC, id ASC
    LOOP
        norm_ipn := UPPER(TRIM(rec.ipn));
        IF NOT EXISTS (
            SELECT 1 FROM parts p
            WHERE p.tenant_id = rec.tenant_id
              AND p.ipn = norm_ipn
              AND p.revision = rec.revision
              AND p.id <> rec.id
        ) THEN
            UPDATE parts
            SET ipn = norm_ipn,
                metadata = jsonb_set(COALESCE(metadata, '{}'::jsonb), '{legacyIpn}', to_jsonb(rec.ipn))
            WHERE id = rec.id;
        END IF;
    END LOOP;

    -- Pass 2: Remaining non-conforming or colliding rows
    FOR rec IN
        SELECT id, tenant_id, ipn, revision, metadata
        FROM parts
        WHERE ipn !~ '^[A-Z]{1,3}-[0-9]{3}$'
        ORDER BY created_at ASC, id ASC
    LOOP
        prefix := LEFT(REGEXP_REPLACE(UPPER(rec.ipn), '[^A-Z]', '', 'g'), 3);
        IF prefix IS NULL OR LENGTH(prefix) = 0 THEN
            prefix := 'SKU';
        END IF;

        candidate := NULL;
        pref_digits := SUBSTRING(rec.ipn FROM '([0-9]{1,3})$');
        IF pref_digits IS NOT NULL THEN
            candidate := prefix || '-' || LPAD(pref_digits, 3, '0');
            IF EXISTS (
                SELECT 1 FROM parts p
                WHERE p.tenant_id = rec.tenant_id
                  AND p.ipn = candidate
                  AND p.revision = rec.revision
                  AND p.id <> rec.id
            ) THEN
                candidate := NULL;
            END IF;
        END IF;

        IF candidate IS NULL THEN
            FOR num IN 1..999 LOOP
                candidate := prefix || '-' || LPAD(num::TEXT, 3, '0');
                EXIT WHEN NOT EXISTS (
                    SELECT 1 FROM parts p
                    WHERE p.tenant_id = rec.tenant_id
                      AND p.ipn = candidate
                      AND p.revision = rec.revision
                      AND p.id <> rec.id
                );
                candidate := NULL;
            END LOOP;
        END IF;

        IF candidate IS NULL THEN
            FOREACH prefix IN ARRAY alt_prefixes LOOP
                FOR num IN 1..999 LOOP
                    candidate := prefix || '-' || LPAD(num::TEXT, 3, '0');
                    EXIT WHEN NOT EXISTS (
                        SELECT 1 FROM parts p
                        WHERE p.tenant_id = rec.tenant_id
                          AND p.ipn = candidate
                          AND p.revision = rec.revision
                          AND p.id <> rec.id
                    );
                    candidate := NULL;
                END LOOP;
                EXIT WHEN candidate IS NOT NULL;
            END LOOP;
        END IF;

        IF candidate IS NULL THEN
            RAISE EXCEPTION 'Unable to allocate standardized SKU for part % (tenant %)', rec.id, rec.tenant_id;
        END IF;

        UPDATE parts
        SET ipn = candidate,
            metadata = jsonb_set(COALESCE(metadata, '{}'::jsonb), '{legacyIpn}', to_jsonb(rec.ipn))
        WHERE id = rec.id;
    END LOOP;
END $$;

-- 3. Normalize supplier_parts.sku to UPPER(TRIM(sku)) (collision-safe, preserving legacySku in metadata)
DO $$
DECLARE
    rec RECORD;
    norm_sku VARCHAR(120);
    cand_sku VARCHAR(120);
    suffix_num INT;
BEGIN
    FOR rec IN
        SELECT id, tenant_id, supplier_id, sku, metadata
        FROM supplier_parts
        WHERE sku <> UPPER(TRIM(sku))
        ORDER BY created_at ASC, id ASC
    LOOP
        norm_sku := LEFT(UPPER(TRIM(rec.sku)), 120);
        cand_sku := norm_sku;

        IF EXISTS (
            SELECT 1 FROM supplier_parts sp
            WHERE sp.tenant_id = rec.tenant_id
              AND sp.supplier_id = rec.supplier_id
              AND sp.sku = cand_sku
              AND sp.id <> rec.id
        ) THEN
            suffix_num := 2;
            WHILE EXISTS (
                SELECT 1 FROM supplier_parts sp
                WHERE sp.tenant_id = rec.tenant_id
                  AND sp.supplier_id = rec.supplier_id
                  AND sp.sku = LEFT(norm_sku, 108) || '-DUP' || suffix_num::TEXT
                  AND sp.id <> rec.id
            ) LOOP
                suffix_num := suffix_num + 1;
            END LOOP;
            cand_sku := LEFT(norm_sku, 108) || '-DUP' || suffix_num::TEXT;
        END IF;

        UPDATE supplier_parts
        SET sku = cand_sku,
            metadata = jsonb_set(COALESCE(metadata, '{}'::jsonb), '{legacySku}', to_jsonb(rec.sku))
        WHERE id = rec.id;
    END LOOP;
END $$;

-- 4. Enforce standardized uppercase SKU constraints
ALTER TABLE parts
    ADD CONSTRAINT chk_parts_ipn_standard CHECK (ipn ~ '^[A-Z]{1,3}-[0-9]{3}$'),
    ADD CONSTRAINT chk_parts_revision_upper CHECK (revision = UPPER(revision));

ALTER TABLE supplier_parts
    ADD CONSTRAINT chk_supplier_parts_sku_upper CHECK (sku = UPPER(sku));

-- 5. Case-insensitive custom_barcode indexes for barcode scanner lookups
CREATE INDEX IF NOT EXISTS idx_stock_locations_lower_barcode
    ON stock_locations (tenant_id, lower(custom_barcode)) WHERE custom_barcode IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_stock_items_lower_barcode
    ON stock_items (tenant_id, lower(custom_barcode)) WHERE custom_barcode IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_supplier_parts_lower_barcode
    ON supplier_parts (tenant_id, lower(custom_barcode)) WHERE custom_barcode IS NOT NULL;
