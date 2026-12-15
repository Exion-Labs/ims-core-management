# IMS Full-VPS Disaster Recovery Runbook

Use this procedure if the Azure VPS is destroyed or unrecoverable.

## Prerequisites (Stored Off-VPS)
1. Fresh Ubuntu VPS with Docker Engine + Docker Compose plugin installed.
2. Access to the `ims-core-management` Git repository (`deploy/vps/`).
3. Off-VPS escrowed copy of `backup.env` (`R2_ACCOUNT_ID`, `R2_BUCKET`, `R2_ACCESS_KEY_ID`, `R2_SECRET_ACCESS_KEY`, `PGBACKREST_CIPHER_PASS`).
4. Note on file attachments: `IMS_S3_BUCKET=ims-prod-files` currently points to `http://localhost:3900` on the VPS; ensure object storage data is backed up separately if needed.

## Recovery Steps
1. Create `/home/azureuser/app` and copy `deploy/vps/*` into `/home/azureuser/app/`.
2. Recreate `/home/azureuser/app/secrets/backup.env` (`chmod 600`) from your escrowed copy.
3. Make scripts executable and run the turnkey bootstrap:
   ```bash
   cd ~/app
   chmod +x backup/scripts/*.sh
   ./backup/scripts/dr-bootstrap.sh
   ```
4. Update GitHub Actions `VPS_HOST` secret (if IP changed) and trigger **Build, Deploy & Release (Production)** (`workflow_dispatch`) to deploy `ims-backend` with all application secrets.
5. Reinstall host `crontab` entries from `backup/docs/BACKUP.md`.
