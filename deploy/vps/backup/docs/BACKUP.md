# IMS PostgreSQL Backup Operations (`pgBackRest` + Cloudflare R2)

## 1. Secrets Setup (`/home/azureuser/app/secrets/backup.env`)
Never commit `secrets/` to Git. On the VPS, create `/home/azureuser/app/secrets/backup.env` (`chmod 600`):

```dotenv
R2_ACCOUNT_ID="<cloudflare-account-id>"
R2_BUCKET="ims-prod-postgres-backups"
R2_ACCESS_KEY_ID="<r2-object-rw-access-key>"
R2_SECRET_ACCESS_KEY="<r2-object-rw-secret-key>"
PGBACKREST_CIPHER_PASS="<48-byte-base64-passphrase>"
RETENTION_FULL="2"

# Optional alerting
TELEGRAM_BOT_TOKEN=""
TELEGRAM_CHAT_ID=""
HC_PING_URL_BACKUP=""
HC_PING_URL_WAL=""
```

Render `/home/azureuser/app/secrets/pgbackrest.conf` (`chmod 640`, group `70` for Alpine `postgres`), then initialize the stanza, verify connectivity, and take an initial full backup before installing cron:

```bash
cd ~/app
./backup/scripts/render-config.sh
docker compose up -d postgres
docker exec -u postgres ims-postgres pgbackrest --stanza=ims stanza-create
./backup/scripts/backup-check.sh
./backup/scripts/backup-full.sh
```

## 2. Daily & Weekly Operations
- **View backup history & PITR window:** `./backup/scripts/backup-info.sh`
- **Manual full backup:** `./backup/scripts/backup-full.sh`
- **Manual differential backup:** `./backup/scripts/backup-diff.sh`
- **Connectivity & integrity verify:** `./backup/scripts/backup-check.sh --verify`

## 3. Recommended Host Crontab (`crontab -e` as `azureuser`)
```cron
0 2 * * 0 /home/azureuser/app/backup/scripts/backup-full.sh >> /home/azureuser/app/backup/logs/cron.log 2>&1
0 2 * * 1-6 /home/azureuser/app/backup/scripts/backup-diff.sh >> /home/azureuser/app/backup/logs/cron.log 2>&1
*/15 * * * * /home/azureuser/app/backup/scripts/monitor-wal.sh >> /home/azureuser/app/backup/logs/cron.log 2>&1
0 3 * * * /home/azureuser/app/backup/scripts/monitor-storage.sh >> /home/azureuser/app/backup/logs/cron.log 2>&1
```
