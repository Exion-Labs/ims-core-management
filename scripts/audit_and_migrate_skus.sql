-- Standalone Operator Pre-Flight Diagnostic Script for Standardized Uppercase SKUs
-- ================================================================================
-- Read-only diagnostic queries (safe to run before deploying V20__standardized_uppercase_skus.sql).
-- To execute the actual migration, start the application so Flyway applies
-- src/main/resources/db/migration/V20__standardized_uppercase_skus.sql automatically
-- (or execute V20__standardized_uppercase_skus.sql inside a transaction if migrating manually).

-- ----------------------------------------------------------------------------
-- SECTION A: DIAGNOSTIC AUDIT (READ-ONLY)
-- ----------------------------------------------------------------------------

-- A1. List all internal parts whose IPN does not conform to ^[A-Z]{1,3}-[0-9]{3}$
SELECT
    p.tenant_id,
    p.id,
    p.ipn AS current_ipn,
    p.revision AS current_revision,
    p.name,
    CASE
        WHEN UPPER(TRIM(p.ipn)) ~ '^[A-Z]{1,3}-[0-9]{3}$' THEN UPPER(TRIM(p.ipn))
        ELSE COALESCE(NULLIF(LEFT(REGEXP_REPLACE(UPPER(p.ipn), '[^A-Z]', '', 'g'), 3), ''), 'SKU')
             || '-' || LPAD(COALESCE(SUBSTRING(p.ipn FROM '([0-9]{1,3})$'), '001'), 3, '0')
    END AS proposed_ipn_preview
FROM parts p
WHERE p.ipn !~ '^[A-Z]{1,3}-[0-9]{3}$'
ORDER BY p.tenant_id, p.created_at;

-- A2. Detect potential case-only collisions on parts (ipn, revision)
SELECT
    tenant_id,
    UPPER(TRIM(ipn)) AS normalized_ipn,
    UPPER(TRIM(revision)) AS normalized_revision,
    COUNT(*) AS row_count,
    ARRAY_AGG(ipn || ' (' || revision || ')' ORDER BY created_at) AS existing_rows
FROM parts
GROUP BY tenant_id, UPPER(TRIM(ipn)), UPPER(TRIM(revision))
HAVING COUNT(*) > 1;

-- A3. List supplier SKUs that are not uppercase/trimmed
SELECT
    sp.tenant_id,
    sp.supplier_id,
    sp.id,
    sp.sku AS current_sku,
    UPPER(TRIM(sp.sku)) AS proposed_sku
FROM supplier_parts sp
WHERE sp.sku <> UPPER(TRIM(sp.sku))
ORDER BY sp.tenant_id, sp.supplier_id, sp.created_at;

-- A4. Detect potential case-only collisions on supplier_parts (supplier_id, sku)
SELECT
    tenant_id,
    supplier_id,
    UPPER(TRIM(sku)) AS normalized_sku,
    COUNT(*) AS row_count,
    ARRAY_AGG(sku ORDER BY created_at) AS existing_skus
FROM supplier_parts
GROUP BY tenant_id, supplier_id, UPPER(TRIM(sku))
HAVING COUNT(*) > 1;

-- ----------------------------------------------------------------------------
-- APPLYING THE MIGRATION
-- ----------------------------------------------------------------------------
-- Do NOT duplicate migration DDL here. Flyway automatically executes
-- src/main/resources/db/migration/V20__standardized_uppercase_skus.sql on startup.
-- If applying manually outside Flyway, execute V20__standardized_uppercase_skus.sql
-- inside BEGIN; ... COMMIT; (or ROLLBACK; for a dry-run test).
