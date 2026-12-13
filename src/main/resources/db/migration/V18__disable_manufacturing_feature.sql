-- Hide Manufacturing module for current client while keeping backend module intact for future clients.

DELETE FROM plan_features WHERE feature_key = 'MANUFACTURING';

UPDATE tenant_feature_overrides
SET enabled = FALSE,
    reason = 'Disabled for current client (Story 5)'
WHERE feature_key = 'MANUFACTURING';
