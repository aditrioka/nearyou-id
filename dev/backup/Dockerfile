# Backup + restore-drill image (#534, database-backup). Runbook: dev/docs/backup-restore.md.
# PostGIS base, not plain postgres: a restore has to CREATE EXTENSION postgis. The PG major must be
# at least the server's (Supabase staging: 17), or pg_dump refuses to run.
FROM postgis/postgis:17-3.5-alpine
RUN apk add --no-cache age aws-cli
# R2 ignores the region. It rejects some of the checksums newer AWS CLIs add by default, so only
# send the ones an operation requires.
ENV AWS_REGION=auto \
    AWS_REQUEST_CHECKSUM_CALCULATION=when_required \
    AWS_RESPONSE_CHECKSUM_VALIDATION=when_required
COPY backup.sh restore-reconcile.sh reconcile.sql /backup/
# The drill restores as a role without superuser (restore-reconcile.sh), as on Supabase. pg_trgm and
# btree_gist are already "trusted", which lets such a role create them.
RUN echo 'trusted = true' >>/usr/local/share/postgresql/extension/postgis.control
USER postgres
ENTRYPOINT []
CMD ["/backup/backup.sh"]
