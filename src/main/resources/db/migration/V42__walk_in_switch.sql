-- One switch now covers walk-in appointments, sales orders, and purchase orders. Each plan and tenant keeps its setting.
UPDATE plan_features SET feature_key = 'WALK_IN' WHERE feature_key = 'WALK_IN_BOOKINGS';
UPDATE tenant_feature_overrides SET feature_key = 'WALK_IN' WHERE feature_key = 'WALK_IN_BOOKINGS';
