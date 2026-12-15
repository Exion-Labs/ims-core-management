FROM postgres:17-alpine

RUN apk update && \
    apk add --no-cache pgbackrest ca-certificates tzdata zstd && \
    pgbackrest version && \
    mkdir -p /etc/pgbackrest /var/log/pgbackrest /var/spool/pgbackrest && \
    chown -R postgres:postgres /var/log/pgbackrest /var/spool/pgbackrest
