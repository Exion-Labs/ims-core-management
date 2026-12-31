-- Entering, correcting, and writing down stock costs needs its own permission.
-- Existing Administrator roles receive it; other roles do not change.
UPDATE roles
SET permissions = permissions || '["STOCK:COST"]'::jsonb
WHERE system_role = TRUE
  AND name = 'Administrator'
  AND NOT (permissions ? 'STOCK:COST');
