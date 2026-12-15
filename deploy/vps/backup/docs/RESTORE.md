# IMS PostgreSQL Restore & PITR Runbook

## 1. Inspect Available Backups & Recovery Window
```bash
cd ~/app
./backup/scripts/restore-list.sh
```

## 2. Safe Isolated Point-in-Time Recovery (Default)
Restores to a separate volume (`ims_pg_pitr_test`) and starts a temporary container on `127.0.0.1:5433` with `archive_mode=off` (never touches `ims_pg_data` or production R2 WALs):

```bash
cd ~/app
./backup/scripts/restore-to-time.sh "2026-12-15 14:55:00+00:00"
```

Inspect the recovered data:
```bash
docker exec -it ims-postgres-pitr-test psql -U ims -d ims
```

Clean up when finished:
```bash
docker rm -f ims-postgres-pitr-test && docker volume rm ims_pg_pitr_test
```

## 3. In-Place Production Restore (Requires Explicit Confirmation)
- **Latest state:** `./backup/scripts/restore-latest.sh` (type `RESTORE-LATEST-IMS-PROD` to confirm)
- **Specific timestamp:** `./backup/scripts/restore-to-time.sh "2026-12-15 14:55:00+00:00" --in-place-prod` (type `OVERWRITE-IMS-PROD` to confirm)

After verification, bring the backend back online via GitHub Actions `deploy-prod.yml` (or `docker start ims-backend`).
