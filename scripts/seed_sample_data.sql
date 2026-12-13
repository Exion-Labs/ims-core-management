-- =============================================================================
-- Demo Tenant Sample Data Seed (`acme-robotics` / `admin@acme-robotics.dev`)
-- =============================================================================
-- Seeds realistic, interconnected domain data (Catalog, BOM, Warehouse, Stock,
-- QC, Partners, Purchasing, Manufacturing, Sales, Returns, Transfers, Payments,
-- Notes, Report Templates, and Audit Trail) ONLY into the demo tenant created
-- by DevDataSeeder (`acme-robotics`), without creating fake tenants, fake plans,
-- fake platform admins, broken S3 attachments, or dead webhook/outbox jobs.
--
-- Safe & idempotent: skips automatically if sample data is already present.
-- =============================================================================

BEGIN;

-- 1. Global Currency Exchange Rates (11 currencies)
WITH currencies AS (
    SELECT unnest(ARRAY['LKR','EUR','GBP','JPY','CAD','AUD','CHF','CNY','INR','SGD','SEK']) AS code
),
pairs AS (
    SELECT
        a.code AS base_currency,
        b.code AS target_currency,
        ROW_NUMBER() OVER (ORDER BY a.code, b.code) AS rn
    FROM currencies a
    CROSS JOIN currencies b
    WHERE a.code <> b.code
)
INSERT INTO exchange_rates (id, base_currency, target_currency, rate, updated_at)
SELECT
    md5('ims-demo-fx-' || base_currency || '-' || target_currency)::uuid,
    base_currency,
    target_currency,
    ROUND((0.5 + (rn % 150) * 0.02)::numeric, 6),
    NOW()
FROM pairs
ON CONFLICT DO NOTHING;

-- 2. Demo Tenant Domain Data (`acme-robotics` / `admin@acme-robotics.dev`)
DO $$
DECLARE
    v_tenant_id UUID;
    v_user_id   UUID;
    v_user_name VARCHAR(200);
    v_rows       CONSTANT INT := 30;
BEGIN
    SELECT id INTO v_tenant_id FROM tenants WHERE slug = 'acme-robotics';
    SELECT id, full_name INTO v_user_id, v_user_name
    FROM users
    WHERE email = 'admin@acme-robotics.dev' AND tenant_id = v_tenant_id;

    IF v_tenant_id IS NULL OR v_user_id IS NULL THEN
        RAISE NOTICE 'Demo tenant acme-robotics not found yet; start ims-backend first so DevDataSeeder provisions it.';
        RETURN;
    END IF;

    IF EXISTS (
        SELECT 1 FROM companies
        WHERE tenant_id = v_tenant_id AND metadata->>'seeded' = 'true'
    ) THEN
        RAISE NOTICE 'Demo sample data already seeded for acme-robotics; skipping.';
        RETURN;
    END IF;

    -- =========================================================================
    -- 2.1 Part Catalog (`part_categories`, `parts`, `parameter_templates`, `part_parameters`)
    -- =========================================================================
    INSERT INTO part_categories (
        id, tenant_id, name, description, parent_id, path, path_string,
        structural, default_location_id, icon, metadata, version,
        created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-cat-' || i)::uuid,
        v_tenant_id,
        (ARRAY[
            'Actuators & Motors','Sensors & LiDAR','Power Distribution','PCB Assemblies',
            'Mechanical Fasteners','Aluminum Extrusions','Cable Harnesses','Enclosures & Chassis',
            'Pneumatics & Valves','Optical Encoders','Battery Packs','Thermal Management',
            'RF & Wireless Modules','Industrial Connectors','Safety Relays'
        ])[1 + ((i - 1) % 15)] || CASE WHEN i > 15 THEN ' Series ' || (i - 15) ELSE '' END,
        'Robotics & automation catalog category #' || i,
        NULL,
        ('demo_cat_' || LPAD(i::text, 3, '0'))::ltree,
        'Category ' || LPAD(i::text, 3, '0'),
        (i <= 3),
        NULL,
        (ARRAY['box','cpu','wrench','layers','tag'])[1 + (i % 5)],
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    -- Parts 1..10 are parent assemblies; 11..30 are sub-components
    INSERT INTO parts (
        id, tenant_id, ipn, name, description, category_id, revision, revision_of_id, variant_of_id,
        unit, minimum_stock, active, locked, assembly, component, trackable, purchaseable, salable, virtual,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-part-' || i)::uuid,
        v_tenant_id,
        'ACM-' || LPAD(i::text, 5, '0'),
        (ARRAY[
            '6-DOF Servo Joint Module','24V Brushless Drive Controller','Solid-State LiDAR Scanner Unit',
            'Smart BMS 48V Pack Assembly','Dual-Channel Motor Driver Board','End-Effector Gripper Subassembly',
            'Industrial Edge Compute Node','Safety Emergency Stop Module','Harmonic Drive Gearhead 50:1',
            'Optical Rotary Encoder Kit','NEMA-23 Stepper Motor 2.8A','Hall-Effect Current Sensor IC',
            'DC-DC Buck Converter 24V-5V','M4x12 Stainless Socket Cap Screw','2020 T-Slot Extrusion Rail 500mm',
            'Shielded CAN-Bus Harness 1.2m','IP67 Die-Cast Controller Housing','24V Solenoid Manifold Valve',
            '2000-PPR Incremental Encoder Disk','LiFePO4 Cylindrical Cell 32700','Anodized Heatsink Plate 80x80mm',
            '2.4GHz Industrial Telemetry Transceiver','M12 8-Pin Aviation Bulkhead Connector','DIN-Rail Force-Guided Safety Relay',
            'Ceramic Bypass Capacitor Array','Precision Shunt Resistor 5mOhm','Polyurethane Timing Belt GT2',
            'Deep-Groove Sealed Bearing 608RS','Silicone Thermal Gap Pad 1.5mm','ESD-Safe Carrier Tray'
        ])[i],
        'Acme Robotics production item #' || i || ' used across BOM, warehouse, purchasing, and fulfillment.',
        md5('ims-demo-cat-' || (1 + ((i - 1) % 15)))::uuid,
        'A',
        NULL,
        NULL,
        (ARRAY['pcs','pcs','pcs','set','m'])[1 + (i % 5)],
        (5 + (i % 20))::numeric(19,4),
        TRUE,
        FALSE,
        (i <= 10),
        (i > 5),
        FALSE,
        TRUE,
        TRUE,
        FALSE,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO parameter_templates (
        id, tenant_id, name, units, description, choices, checkbox, default_category_id,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-ptpl-' || i)::uuid,
        v_tenant_id,
        (ARRAY[
            'Operating Voltage','Rated Current','Mass','Operating Temp Max','Ingress Rating',
            'Torque Rating','Shaft Diameter','Lead Length','Mounting Pitch','Thermal Resistance'
        ])[i],
        (ARRAY['V','A','g','C',NULL,'Nm','mm','mm','mm','K/W'])[i],
        'Technical specification #' || i,
        CASE WHEN i = 5 THEN 'IP20,IP54,IP65,IP67,IP68' ELSE NULL END,
        FALSE,
        md5('ims-demo-cat-' || i)::uuid,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 10) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO part_parameters (
        id, tenant_id, part_id, template_id, value_text, value_numeric,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-pparam-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || i)::uuid,
        md5('ims-demo-ptpl-' || (1 + ((i - 1) % 10)))::uuid,
        CASE WHEN (1 + ((i - 1) % 10)) = 5 THEN 'IP67' ELSE (12 + i * 1.5)::text END,
        CASE WHEN (1 + ((i - 1) % 10)) = 5 THEN NULL ELSE (12 + i * 1.5)::double precision END,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    -- =========================================================================
    -- 2.2 Warehouse Locations, Stock, Tracking & QC (`stock_locations`, `stock_items`, ...)
    -- =========================================================================
    INSERT INTO stock_locations (
        id, tenant_id, name, description, parent_id, path, path_string, location_type,
        structural, external_location, custom_barcode, metadata, version,
        created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-loc-' || i)::uuid,
        v_tenant_id,
        'Zone ' || CHR(65 + ((i - 1) / 6)) || ' - Bin ' || LPAD(i::text, 2, '0'),
        'Robotics assembly & component storage bin #' || i,
        NULL,
        ('demo_loc_' || LPAD(i::text, 3, '0'))::ltree,
        'Zone ' || CHR(65 + ((i - 1) / 6)) || ' - Bin ' || LPAD(i::text, 2, '0'),
        (ARRAY['WAREHOUSE','ROOM','AISLE','RACK','SHELF','BIN'])[1 + (i % 6)],
        FALSE,
        FALSE,
        'ACM-LOC-' || LPAD(i::text, 4, '0'),
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO stock_items (
        id, tenant_id, part_id, location_id, parent_item_id, installed_in_id, customer_id,
        quantity, serial_number, batch_code, status, expiry_date, purchase_price, currency,
        packaging, is_building, custom_barcode, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-stock-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || i)::uuid,
        md5('ims-demo-loc-' || i)::uuid,
        NULL,
        NULL,
        NULL,
        (60 + i * 3)::numeric(19,4),
        NULL,
        'LOT-2026-' || LPAD((1 + (i % 12))::text, 2, '0'),
        'OK',
        (CURRENT_DATE + (180 + i * 5))::date,
        (18.50 + i * 2.25)::numeric(19,4),
        'LKR',
        'ESD Reel / Tray',
        FALSE,
        'ACM-STK-' || LPAD(i::text, 5, '0'),
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO stock_item_tracking (
        id, tenant_id, stock_item_id, part_id, tracking_type, quantity_delta, quantity_after,
        location_id, notes, user_id, metadata, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-stk-trk-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-stock-' || i)::uuid,
        md5('ims-demo-part-' || i)::uuid,
        (ARRAY['STOCK_ADDED','STOCK_COUNTED','PO_RECEIVED'])[1 + (i % 3)],
        (60 + i * 3)::numeric(19,4),
        (60 + i * 3)::numeric(19,4),
        md5('ims-demo-loc-' || i)::uuid,
        'Initial receiving & cycle count verification #' || i,
        v_user_id,
        '{"seeded":true}'::jsonb,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO part_stock_summaries (
        id, tenant_id, part_id, in_stock, allocated_to_builds, allocated_to_sales,
        on_order, in_production, metadata, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-pss-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || i)::uuid,
        (60 + i * 3)::numeric(19,4),
        CASE WHEN i BETWEEN 11 AND 20 THEN 4::numeric(19,4) ELSE 0::numeric(19,4) END,
        CASE WHEN i % 4 < 2 THEN (2 + (i % 6))::numeric(19,4) ELSE 0::numeric(19,4) END,
        CASE WHEN i % 4 <> 3 THEN (10 + (i % 20))::numeric(19,4) ELSE 0::numeric(19,4) END,
        CASE WHEN i <= 10 THEN 5::numeric(19,4) ELSE 0::numeric(19,4) END,
        '{"seeded":true}'::jsonb,
        NOW(),
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO part_test_templates (
        id, tenant_id, part_id, test_name, description, required, requires_value, requires_attachment,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-ptt-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || i)::uuid,
        'Incoming QA Inspection #' || LPAD(i::text, 2, '0'),
        'Dimensional tolerance & electrical continuity check #' || i,
        TRUE,
        (i % 2 = 0),
        FALSE,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO stock_item_test_results (
        id, tenant_id, stock_item_id, template_id, test_name, passed, value, notes,
        attachment_id, tested_by, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-sitr-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-stock-' || i)::uuid,
        md5('ims-demo-ptt-' || i)::uuid,
        'Incoming QA Inspection #' || LPAD(i::text, 2, '0'),
        (i % 10 <> 0),
        (98 + (i % 3))::text || '%',
        'QA bench verification completed for batch #' || i,
        NULL,
        v_user_id,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    -- =========================================================================
    -- 2.3 Business Partners & Sourcing (`companies`, `contacts`, `addresses`, `supplier_parts`, ...)
    -- =========================================================================
    INSERT INTO companies (
        id, tenant_id, name, code, description, website, email, phone, tax_id,
        default_currency, supplier, manufacturer, customer, internal_company, active,
        default_payment_terms, credit_limit, credit_hold, credit_hold_reason,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-comp-' || i)::uuid,
        v_tenant_id,
        (ARRAY[
            'Mouser Industrial Electronics','DigiKey Global Components','Maxon Precision Motors',
            'Harmonic Drive Systems','Apex CNC Machining','Würth Elektronik Supply',
            'Omron Automation Partners','TE Connectivity Direct','Sick Sensor Intelligence',
            'Phoenix Contact Distribution','Boston Dynamics Integrators','Clearpath Logistics Corp',
            'Fanuc Regional Supply','Kuka Material Handling','Universal Cobotics Ltd'
        ])[1 + ((i - 1) % 15)] || CASE WHEN i > 15 THEN ' (' || (ARRAY['East','West','EU','APAC'])[1 + (i % 4)] || ')' ELSE '' END,
        'COMP-' || LPAD(i::text, 3, '0'),
        'Approved supplier, OEM manufacturer & fulfillment partner #' || i,
        'https://partner-' || LPAD(i::text, 2, '0') || '.example.com',
        'orders@partner-' || LPAD(i::text, 2, '0') || '.example.com',
        '+1-555-01' || LPAD(i::text, 2, '0'),
        'US-EIN-94' || LPAD(i::text, 5, '0'),
        'LKR',
        TRUE,
        TRUE,
        TRUE,
        FALSE,
        TRUE,
        (ARRAY['DUE_ON_RECEIPT','NET_15','NET_30','NET_60'])[1 + (i % 4)],
        (25000 + i * 1500)::numeric(19,4),
        FALSE,
        NULL,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO contacts (
        id, tenant_id, company_id, name, role_title, email, phone, primary_contact,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-contact-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-comp-' || i)::uuid,
        (ARRAY[
            'Sarah Chen','Marcus Weber','Elena Rostova','David Kim','Hannah Abbott',
            'Lucas Meyer','Priya Patel','Liam O''Connor','Sofia Alvarez','Kenji Takahashi'
        ])[1 + ((i - 1) % 10)] || ' #' || i,
        (ARRAY['Account Executive','Procurement Lead','Fulfillment Coordinator','Field Applications Engineer'])[1 + (i % 4)],
        'contact' || i || '@partner-' || LPAD(i::text, 2, '0') || '.example.com',
        '+1-555-02' || LPAD(i::text, 2, '0'),
        TRUE,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO addresses (
        id, tenant_id, company_id, label, line1, line2, city, state_region, postal_code, country,
        primary_shipping, primary_billing, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-addr-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-comp-' || i)::uuid,
        'HQ & Distribution Dock',
        (200 + i * 4) || ' Innovation Way',
        'Dock ' || (1 + (i % 8)),
        (ARRAY['Austin','Boston','Seattle','Pittsburgh','San Jose'])[1 + (i % 5)],
        (ARRAY['TX','MA','WA','PA','CA'])[1 + (i % 5)],
        LPAD((78701 + i)::text, 5, '0'),
        'US',
        TRUE,
        TRUE,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO manufacturer_parts (
        id, tenant_id, part_id, manufacturer_id, mpn, description, datasheet_url,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-mfrp-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || i)::uuid,
        md5('ims-demo-comp-' || i)::uuid,
        'MPN-ACM-' || LPAD(i::text, 5, '0'),
        'OEM qualified manufacturer part #' || i,
        'https://datasheets.acme-robotics.dev/mpn-' || LPAD(i::text, 5, '0') || '.pdf',
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO supplier_parts (
        id, tenant_id, part_id, supplier_id, manufacturer_part_id, sku, description,
        pack_quantity, moq, multiple, lead_time_days, currency, custom_barcode, active,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-supp-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || i)::uuid,
        md5('ims-demo-comp-' || i)::uuid,
        md5('ims-demo-mfrp-' || i)::uuid,
        'SKU-ACM-' || LPAD(i::text, 5, '0'),
        'Approved vendor catalog SKU #' || i,
        1,
        1,
        1,
        (3 + (i % 14)),
        'LKR',
        'ACM-SP-' || LPAD(i::text, 5, '0'),
        TRUE,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO supplier_price_breaks (
        id, tenant_id, supplier_part_id, min_quantity, unit_price, currency,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-spb-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-supp-' || i)::uuid,
        1,
        (18.00 + i * 2.10)::numeric(19,6),
        'LKR',
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    -- =========================================================================
    -- 2.4 Purchasing (`purchase_orders`, `purchase_order_line_items`, `purchase_order_extra_lines`)
    -- =========================================================================
    INSERT INTO purchase_orders (
        id, tenant_id, reference, description, supplier_id, supplier_reference, status, currency,
        destination_location_id, issue_date, target_date, complete_date, notes,
        discount_type, discount_value, payment_status, payment_terms, due_date,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-po-' || i)::uuid,
        v_tenant_id,
        'PO-SEED-' || LPAD(i::text, 4, '0'),
        'Component restock order #' || i,
        md5('ims-demo-comp-' || i)::uuid,
        'VND-QUOTE-' || LPAD(i::text, 4, '0'),
        (ARRAY['PENDING','PLACED','IN_PROGRESS','COMPLETE'])[1 + (i % 4)],
        'LKR',
        md5('ims-demo-loc-' || i)::uuid,
        (CURRENT_DATE - i)::date,
        (CURRENT_DATE + (14 - (i % 10)))::date,
        CASE WHEN i % 4 = 3 THEN (CURRENT_DATE - (i % 5))::date ELSE NULL END,
        'Replenishment purchase order #' || i,
        CASE WHEN i % 5 = 0 THEN 'PERCENT' ELSE 'NONE' END,
        CASE WHEN i % 5 = 0 THEN 5.0 ELSE 0.0 END,
        (ARRAY['UNPAID','PARTIALLY_PAID','PAID'])[1 + (i % 3)],
        (ARRAY['DUE_ON_RECEIPT','NET_15','NET_30','NET_60'])[1 + (i % 4)],
        (CURRENT_DATE + 30)::date,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO purchase_order_line_items (
        id, tenant_id, purchase_order_id, supplier_part_id, part_id, quantity, received,
        pack_quantity, unit_price, currency, destination_location_id, target_date,
        reference, notes, discount_percent, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-poli-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-po-' || i)::uuid,
        md5('ims-demo-supp-' || i)::uuid,
        md5('ims-demo-part-' || i)::uuid,
        (10 + (i % 20))::numeric(19,4),
        CASE WHEN i % 4 = 3 THEN (10 + (i % 20))::numeric(19,4) ELSE 0 END,
        1,
        (18.00 + i * 2.10)::numeric(19,6),
        'LKR',
        md5('ims-demo-loc-' || i)::uuid,
        (CURRENT_DATE + 14)::date,
        'POLI-' || LPAD(i::text, 4, '0'),
        'Standard vendor pack line #' || i,
        (i % 6)::numeric(7,4),
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO purchase_order_extra_lines (
        id, tenant_id, purchase_order_id, reference, description, quantity, unit_price, currency,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-poel-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-po-' || i)::uuid,
        'FREIGHT-' || LPAD(i::text, 4, '0'),
        'Insured courier freight & customs handling #' || i,
        1,
        (25.00 + (i % 35))::numeric(19,6),
        'LKR',
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    -- =========================================================================
    -- 2.5 BOM & Manufacturing (`bom_items`, `bom_item_substitutes`, `build_orders`, ...)
    -- =========================================================================
    -- 30 unique BOM pairs: parent assemblies 1..10 x sub-components 11..20
    INSERT INTO bom_items (
        id, tenant_id, part_id, sub_part_id, quantity, reference, optional, consumable,
        allow_variants, inherited, notes, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-bom-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-part-' || (1 + ((i - 1) % 10)))::uuid,
        md5('ims-demo-part-' || (11 + ((i - 1) / 10) * 3 + ((i - 1) % 3)))::uuid,
        (1 + (i % 4))::numeric(19,4),
        'U' || i,
        FALSE,
        (i % 10 = 0),
        TRUE,
        FALSE,
        'Assembly BOM requirement #' || i,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO bom_item_substitutes (
        id, tenant_id, bom_item_id, part_id, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-boms-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-bom-' || i)::uuid,
        md5('ims-demo-part-' || (21 + ((i - 1) % 10)))::uuid,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO build_orders (
        id, tenant_id, reference, title, part_id, quantity, completed, parent_build_id,
        sales_order_id, status, source_location_id, destination_location_id, target_date,
        completion_date, notes, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-bo-' || i)::uuid,
        v_tenant_id,
        'BO-SEED-' || LPAD(i::text, 4, '0'),
        'Production Run #' || i,
        md5('ims-demo-part-' || (1 + ((i - 1) % 10)))::uuid,
        (5 + (i % 10))::numeric(19,4),
        CASE WHEN i % 3 = 2 THEN (5 + (i % 10))::numeric(19,4) ELSE 0 END,
        NULL,
        NULL,
        (ARRAY['PENDING','PRODUCTION','COMPLETED'])[1 + (i % 3)],
        md5('ims-demo-loc-' || i)::uuid,
        md5('ims-demo-loc-' || (1 + (i % v_rows)))::uuid,
        (CURRENT_DATE + 10)::date,
        CASE WHEN i % 3 = 2 THEN CURRENT_DATE ELSE NULL END,
        'Robotics subassembly build run #' || i,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO build_lines (
        id, tenant_id, build_order_id, bom_item_id, sub_part_id, quantity, consumed,
        reference, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-bl-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-bo-' || i)::uuid,
        md5('ims-demo-bom-' || i)::uuid,
        md5('ims-demo-part-' || (11 + ((i - 1) / 10) * 3 + ((i - 1) % 3)))::uuid,
        (5 + (i % 10))::numeric(19,4),
        CASE WHEN i % 3 = 2 THEN (5 + (i % 10))::numeric(19,4) ELSE 0 END,
        'BL-' || LPAD(i::text, 3, '0'),
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO build_allocations (
        id, tenant_id, build_order_id, build_line_id, stock_item_id, install_into_id,
        quantity, consumed, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-balloc-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-bo-' || i)::uuid,
        md5('ims-demo-bl-' || i)::uuid,
        md5('ims-demo-stock-' || (11 + ((i - 1) / 10) * 3 + ((i - 1) % 3)))::uuid,
        NULL,
        (1 + (i % 3))::numeric(19,4),
        (i % 3 = 2),
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    -- =========================================================================
    -- 2.6 Fulfillment, Returns, Transfers & Order Payments
    -- =========================================================================
    INSERT INTO sales_orders (
        id, tenant_id, reference, customer_id, customer_reference, description, status, currency,
        order_date, target_date, shipment_date, notes,
        discount_type, discount_value, payment_status, payment_terms, due_date,
        version, created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-so-' || i)::uuid,
        v_tenant_id,
        'SO-SEED-' || LPAD(i::text, 4, '0'),
        md5('ims-demo-comp-' || i)::uuid,
        'CUST-PO-' || LPAD(i::text, 4, '0'),
        'Customer fulfillment order #' || i,
        (ARRAY['PENDING','IN_PROGRESS','SHIPPED','COMPLETE'])[1 + (i % 4)],
        'LKR',
        (CURRENT_DATE - i)::date,
        (CURRENT_DATE + 7)::date,
        CASE WHEN i % 4 >= 2 THEN CURRENT_DATE ELSE NULL END,
        'Customer robotics equipment order #' || i,
        CASE WHEN i % 4 = 0 THEN 'PERCENT' ELSE 'NONE' END,
        CASE WHEN i % 4 = 0 THEN 10.0 ELSE 0.0 END,
        (ARRAY['UNPAID','PARTIALLY_PAID','PAID'])[1 + (i % 3)],
        (ARRAY['DUE_ON_RECEIPT','NET_15','NET_30','NET_60'])[1 + (i % 4)],
        (CURRENT_DATE + 30)::date,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO sales_order_line_items (
        id, tenant_id, sales_order_id, part_id, quantity, shipped, sale_price, sale_price_currency,
        reference, notes, discount_percent, created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-soli-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-so-' || i)::uuid,
        md5('ims-demo-part-' || i)::uuid,
        (4 + (i % 10))::numeric(19,6),
        CASE WHEN i % 4 >= 2 THEN (4 + (i % 10))::numeric(19,6) ELSE 0 END,
        (55.00 + i * 3.50)::numeric(19,6),
        'LKR',
        'SOLI-' || LPAD(i::text, 4, '0'),
        'Fulfillment line #' || i,
        (i % 5)::numeric(7,4),
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO sales_order_shipments (
        id, tenant_id, sales_order_id, reference, tracking_number, invoice_number, carrier,
        shipment_date, delivery_date, notes, created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-sos-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-so-' || i)::uuid,
        'SHP-SEED-' || LPAD(i::text, 4, '0'),
        '1ZACME99' || LPAD(i::text, 8, '0'),
        'INV-ACM-' || LPAD(i::text, 5, '0'),
        (ARRAY['UPS','FedEx','DHL','USPS'])[1 + (i % 4)],
        (CURRENT_DATE - (i % 10))::date,
        (CURRENT_DATE - (i % 5))::date,
        'Outbound pallet & parcel dispatch #' || i,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO sales_order_allocations (
        id, tenant_id, line_item_id, shipment_id, stock_item_id, quantity, shipped,
        created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-soa-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-soli-' || i)::uuid,
        md5('ims-demo-sos-' || i)::uuid,
        md5('ims-demo-stock-' || i)::uuid,
        (2 + (i % 6))::numeric(19,6),
        (i % 4 >= 2),
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, v_rows) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO return_orders (
        id, tenant_id, reference, customer_id, sales_order_id, status, description,
        target_date, completion_date, notes, currency, resolution_type, replacement_sales_order_id,
        restocking_fee, version, created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-ro-' || i)::uuid,
        v_tenant_id,
        'RMA-SEED-' || LPAD(i::text, 4, '0'),
        md5('ims-demo-comp-' || i)::uuid,
        md5('ims-demo-so-' || i)::uuid,
        (ARRAY['PENDING','IN_PROGRESS','COMPLETE'])[1 + (i % 3)],
        'Customer warranty / return authorization #' || i,
        (CURRENT_DATE + 7)::date,
        CASE WHEN i % 3 = 2 THEN CURRENT_DATE ELSE NULL END,
        'Field RMA evaluation #' || i,
        'LKR',
        (ARRAY['REFUND','EXCHANGE','MIXED','STORE_CREDIT'])[1 + (i % 4)],
        NULL,
        (i % 10)::numeric(19,4),
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO return_order_line_items (
        id, tenant_id, return_order_id, stock_item_id, part_id, sales_order_line_item_id,
        serial_number, quantity, received_location_id, outcome, unit_credit_price, price_overridden,
        notes, created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-roli-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-ro-' || i)::uuid,
        md5('ims-demo-stock-' || i)::uuid,
        md5('ims-demo-part-' || i)::uuid,
        md5('ims-demo-soli-' || i)::uuid,
        NULL,
        1::numeric(19,6),
        md5('ims-demo-loc-' || i)::uuid,
        (ARRAY['PENDING','RETURN','REPAIR','SCRAP'])[1 + (i % 4)],
        (50.00 + i * 2)::numeric(19,6),
        FALSE,
        'Returned unit bench inspection #' || i,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO return_order_settlements (
        id, tenant_id, return_order_id, settlement_type, amount, currency, payment_method,
        reference, settled_at, remaining_credit_amount, notes, voided, voided_at, void_reason, voided_by,
        metadata, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-ros-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-ro-' || i)::uuid,
        (ARRAY['CUSTOMER_REFUND','STORE_CREDIT','CUSTOMER_PAYMENT','INVOICE_BALANCE_OFFSET'])[1 + (i % 4)],
        (45.00 + i * 2)::numeric(19,4),
        'LKR',
        (ARRAY['CARD','STORE_CREDIT','BANK_TRANSFER','INVOICE_OFFSET'])[1 + (i % 4)],
        'RMA-SET-' || LPAD(i::text, 4, '0'),
        NOW() - (i || ' hours')::interval,
        CASE WHEN i % 4 = 1 THEN (25.00 + i)::numeric(19,4) ELSE NULL END,
        'RMA financial settlement #' || i,
        FALSE,
        NULL,
        NULL,
        NULL,
        '{"seeded":true}'::jsonb,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO purchase_return_orders (
        id, tenant_id, reference, supplier_id, purchase_order_id, status, resolution_type,
        currency, shipped_date, target_date, completion_date, tracking_number, carrier,
        debit_note_reference, description, notes, metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-rtv-' || i)::uuid,
        v_tenant_id,
        'RTV-SEED-' || LPAD(i::text, 4, '0'),
        md5('ims-demo-comp-' || i)::uuid,
        md5('ims-demo-po-' || i)::uuid,
        (ARRAY['PENDING','SHIPPED','IN_PROGRESS','COMPLETE'])[1 + (i % 4)],
        (ARRAY['REPLACEMENT','REFUND','CREDIT_NOTE','MIXED'])[1 + (i % 4)],
        'LKR',
        CASE WHEN i % 4 >= 1 THEN (CURRENT_DATE - 2)::date ELSE NULL END,
        (CURRENT_DATE + 10)::date,
        CASE WHEN i % 4 = 3 THEN CURRENT_DATE ELSE NULL END,
        'RTV-TRK-' || LPAD(i::text, 5, '0'),
        'UPS',
        'DN-ACM-' || LPAD(i::text, 4, '0'),
        'Vendor return-to-supplier order #' || i,
        'Non-conforming incoming lot return #' || i,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO purchase_return_line_items (
        id, tenant_id, purchase_return_order_id, stock_item_id, part_id, supplier_part_id,
        purchase_order_line_item_id, source_return_order_line_id, quantity, unit_debit_price,
        expected_replacement_qty, replacement_received_qty, reason, notes, metadata, version,
        created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-rtvli-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-rtv-' || i)::uuid,
        md5('ims-demo-stock-' || i)::uuid,
        md5('ims-demo-part-' || i)::uuid,
        md5('ims-demo-supp-' || i)::uuid,
        md5('ims-demo-poli-' || i)::uuid,
        md5('ims-demo-roli-' || i)::uuid,
        2::numeric(19,4),
        (18.00 + i * 2.10)::numeric(19,6),
        1::numeric(19,4),
        CASE WHEN i % 4 = 3 THEN 1::numeric(19,4) ELSE 0::numeric(19,4) END,
        'Out-of-spec QA measurement on lot #' || i,
        'RTV line item #' || i,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO purchase_return_settlements (
        id, tenant_id, purchase_return_order_id, settlement_type, amount, currency, payment_method,
        reference, settled_at, remaining_credit_amount, notes, voided, voided_at, void_reason, voided_by,
        metadata, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-rtvs-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-rtv-' || i)::uuid,
        (ARRAY['SUPPLIER_REFUND','SUPPLIER_CREDIT_NOTE','PO_BALANCE_OFFSET'])[1 + (i % 3)],
        (36.00 + i * 2)::numeric(19,4),
        'LKR',
        (ARRAY['BANK_TRANSFER','CREDIT_NOTE','PO_OFFSET'])[1 + (i % 3)],
        'RTV-SET-' || LPAD(i::text, 4, '0'),
        NOW() - (i || ' hours')::interval,
        CASE WHEN i % 3 = 1 THEN (18.00 + i)::numeric(19,4) ELSE NULL END,
        'Supplier debit/credit settlement #' || i,
        FALSE,
        NULL,
        NULL,
        NULL,
        '{"seeded":true}'::jsonb,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO transfer_orders (
        id, tenant_id, reference, source_location_id, destination_location_id, status, description,
        target_date, completion_date, notes, version, created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-to-' || i)::uuid,
        v_tenant_id,
        'TO-SEED-' || LPAD(i::text, 4, '0'),
        md5('ims-demo-loc-' || i)::uuid,
        md5('ims-demo-loc-' || (1 + (i % v_rows)))::uuid,
        (ARRAY['PENDING','IN_TRANSIT','COMPLETE'])[1 + (i % 3)],
        'Internal warehouse bin rebalancing #' || i,
        (CURRENT_DATE + 3)::date,
        CASE WHEN i % 3 = 2 THEN CURRENT_DATE ELSE NULL END,
        'Line-side kitting stock transfer #' || i,
        0,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO transfer_order_line_items (
        id, tenant_id, transfer_order_id, stock_item_id, quantity, received, notes,
        created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-toli-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-to-' || i)::uuid,
        md5('ims-demo-stock-' || i)::uuid,
        (3 + (i % 6))::numeric(19,6),
        (i % 3 = 2),
        'Transfer line #' || i,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, 15) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO customer_payment_receipts (
        id, tenant_id, receipt_number, customer_id, amount, unapplied_amount, currency, payment_method,
        reference, received_at, notes, voided, voided_at, void_reason, voided_by,
        metadata, version, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-cpr-' || i)::uuid,
        v_tenant_id,
        'RCPT-SEED-' || LPAD(i::text, 4, '0'),
        md5('ims-demo-comp-' || i)::uuid,
        (250.00 + i * 15)::numeric(19,4),
        (50.00 + i * 2)::numeric(19,4),
        'LKR',
        (ARRAY['CASH','CARD','BANK_TRANSFER','CHECK'])[1 + (i % 4)],
        'WIRE-ACM-' || LPAD(i::text, 5, '0'),
        NOW() - (i || ' hours')::interval,
        'Customer remittance receipt #' || i,
        FALSE,
        NULL,
        NULL,
        NULL,
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 20) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO sales_order_payments (
        id, tenant_id, sales_order_id, amount, currency, payment_method, customer_receipt_id,
        source_rma_settlement_id, reference, paid_at, notes, voided, voided_at, void_reason, voided_by,
        metadata, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-sop-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-so-' || i)::uuid,
        (150.00 + i * 10)::numeric(19,4),
        'LKR',
        (ARRAY['CUSTOMER_ADVANCE','CARD','BANK_TRANSFER','CASH'])[1 + (i % 4)],
        md5('ims-demo-cpr-' || i)::uuid,
        NULL,
        'SOP-ACM-' || LPAD(i::text, 5, '0'),
        NOW() - (i || ' hours')::interval,
        'Applied customer payment #' || i,
        FALSE,
        NULL,
        NULL,
        NULL,
        '{"seeded":true}'::jsonb,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 20) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO purchase_order_payments (
        id, tenant_id, purchase_order_id, amount, currency, payment_method, source_rtv_settlement_id,
        reference, paid_at, notes, voided, voided_at, void_reason, voided_by,
        metadata, created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-pop-' || i)::uuid,
        v_tenant_id,
        md5('ims-demo-po-' || i)::uuid,
        (140.00 + i * 8)::numeric(19,4),
        'LKR',
        (ARRAY['BANK_TRANSFER','CHECK','CARD','CASH'])[1 + (i % 4)],
        NULL,
        'POP-ACM-' || LPAD(i::text, 5, '0'),
        NOW() - (i || ' hours')::interval,
        'Vendor invoice disbursement #' || i,
        FALSE,
        NULL,
        NULL,
        NULL,
        '{"seeded":true}'::jsonb,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 20) AS s(i)
    ON CONFLICT DO NOTHING;

    -- =========================================================================
    -- 2.7 Operational Notes, Report Templates & Demo Audit Trail
    -- =========================================================================
    INSERT INTO notes (
        id, tenant_id, entity_type, entity_id, content, metadata, version,
        created_at, updated_at, created_by, updated_by
    )
    SELECT
        md5('ims-demo-note-' || i)::uuid,
        v_tenant_id,
        (ARRAY['Part','Company','PurchaseOrder','SalesOrder','BuildOrder'])[1 + (i % 5)],
        CASE (1 + (i % 5))
            WHEN 1 THEN md5('ims-demo-part-' || i)::uuid
            WHEN 2 THEN md5('ims-demo-comp-' || i)::uuid
            WHEN 3 THEN md5('ims-demo-po-' || i)::uuid
            WHEN 4 THEN md5('ims-demo-so-' || i)::uuid
            ELSE md5('ims-demo-bo-' || i)::uuid
        END,
        'Operational note #' || i || ': engineering spec & warehouse readiness verified.',
        '{"seeded":true}'::jsonb,
        0,
        NOW() - (i || ' hours')::interval,
        NOW(),
        v_user_id,
        v_user_id
    FROM generate_series(1, 20) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO report_templates (
        id, tenant_id, name, entity_type, template_html, page_size, enabled,
        created_at, updated_at, created_by, updated_by, metadata
    )
    SELECT
        md5('ims-demo-rtpl-' || i)::uuid,
        v_tenant_id,
        (ARRAY[
            'Standard Purchase Order PDF',
            'Commercial Sales Packing Slip',
            'Assembly Build Traveler',
            'Customer RMA Return Label',
            'Stock Bin Identification Sheet'
        ])[i],
        (ARRAY['PURCHASE_ORDER','SALES_ORDER','BUILD_ORDER','RETURN_ORDER','STOCK_ITEM'])[i],
        '<html><body><h1>Acme Robotics — {{reference}}</h1><p>Generated document</p></body></html>',
        'A4',
        TRUE,
        NOW() - (i || ' days')::interval,
        NOW(),
        v_user_id,
        v_user_id,
        '{"seeded":true}'::jsonb
    FROM generate_series(1, 5) AS s(i)
    ON CONFLICT DO NOTHING;

    INSERT INTO audit_event (
        id, tenant_id, occurred_at, actor_type, actor_id, actor_name, support_session_id,
        request_id, ip, entity_type, entity_id, action, changes, reason, metadata,
        created_at, updated_at, created_by, updated_by,
        event_key, category, entity_label, outcome, source, user_agent, correlation_id,
        before_state, after_state, details
    )
    SELECT
        md5('ims-demo-audit-' || i)::uuid,
        v_tenant_id,
        NOW() - (i || ' minutes')::interval,
        'USER',
        v_user_id,
        COALESCE(v_user_name, 'Alice Vance'),
        NULL,
        'req-demo-' || LPAD(i::text, 4, '0'),
        '10.0.1.' || (10 + i),
        (ARRAY['Part','StockItem','PurchaseOrder','SalesOrder','BuildOrder'])[1 + (i % 5)],
        md5('ims-demo-part-' || i)::uuid,
        (ARRAY['CREATE','UPDATE','APPROVE','SHIP','COMPLETE'])[1 + (i % 5)],
        '[{"field":"status","old":"PENDING","new":"ACTIVE"}]'::jsonb,
        'Initial demo workspace activity #' || i,
        '{"seeded":true}'::jsonb,
        NOW() - (i || ' minutes')::interval,
        NOW() - (i || ' minutes')::interval,
        v_user_id,
        v_user_id,
        'demo-evt-' || LPAD(i::text, 4, '0'),
        (ARRAY['CATALOG_BOM','WAREHOUSE_CONFIG','PURCHASING','FULFILLMENT','MANUFACTURING'])[1 + (i % 5)],
        'ACM-' || LPAD(i::text, 5, '0'),
        'SUCCESS',
        'WEB_UI',
        'Mozilla/5.0 (AcmeDemoWorkspace)',
        'corr-demo-' || LPAD(i::text, 4, '0'),
        '{"status":"PENDING"}'::jsonb,
        '{"status":"ACTIVE"}'::jsonb,
        jsonb_build_object('seed_index', i)
    FROM generate_series(1, 25) AS s(i)
    ON CONFLICT DO NOTHING;

    RAISE NOTICE 'Successfully seeded rich demo sample data for acme-robotics (%).', v_tenant_id;
END $$;

COMMIT;
