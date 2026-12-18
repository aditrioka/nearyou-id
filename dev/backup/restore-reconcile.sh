#!/usr/bin/env bash
# Restore a backup, then re-apply account deletions (#534, docs/04 § Post-restore reconciliation).
#
# Without RESTORE_DSN this is the drill: it starts a throwaway Postgres inside this container,
# restores into it and throws it away, so no personal data leaves the job. The monthly verify job and
# the staging drill run exactly this. With RESTORE_DSN it restores into that database, which must not
# hold the app's tables yet (disaster recovery; steps around it: dev/docs/backup-restore.md).
#
# Env: BACKUP_BUCKET, DELETION_LOG_BUCKET, AWS_ENDPOINT_URL,
#      AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY (an R2 token that can only read, on those two buckets),
#      AGE_IDENTITY (AGE-SECRET-KEY-…; only ever piped to age, never written to a file),
#      BACKUP_KEY (optional; default: the newest weekly/ object, refused when older than
#      MAX_BACKUP_AGE_HOURS, so a backup job that silently stopped fails this one),
#      RESTORE_DSN (optional, see above; put its password in PGPASSWORD, not in the DSN),
#      RECONCILE_ONLY=1 (optional): RESTORE_DSN was already restored by other means, such as Supabase's
#      own daily backup; only replay the deletions and check. Needs no AGE_IDENTITY or BACKUP_BUCKET,
#      ALLOW_INCOMPLETE_LOG=1 (optional): accept deletions that are missing from the off-site log.
set -Eeuo pipefail
umask 077

: "${DELETION_LOG_BUCKET:?}" "${AWS_ENDPOINT_URL:?}" "${AWS_ACCESS_KEY_ID:?}" "${AWS_SECRET_ACCESS_KEY:?}"
[[ "${RECONCILE_ONLY:-}" == 1 ]] || : "${BACKUP_BUCKET:?}" "${AGE_IDENTITY:?}"
MAX_BACKUP_AGE_HOURS="${MAX_BACKUP_AGE_HOURS:-192}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

WORK="$(mktemp -d)"
finish() {
    local status=$?
    [[ ! -d "$WORK/pg" ]] || pg_ctl -D "$WORK/pg" -m immediate stop >/dev/null 2>&1 || true
    rm -rf "$WORK"
    [[ $status -eq 0 ]] || echo "event=db_restore status=failed exit=$status" >&2
}
trap finish EXIT
step() { echo "event=db_restore step=$1 seconds=$SECONDS ${2:-}"; }

# Terse: the DETAIL and CONTEXT of an error quote rows, and this output goes to a log.
sql() { psql "$RESTORE_DSN" -X -q -v ON_ERROR_STOP=1 -v VERBOSITY=terse -v SHOW_CONTEXT=never "$@"; }

# 1. The deletion log, before anything is restored: if it cannot be read, no personal data lands anywhere.
# An empty one is legitimate (nobody deleted yet).
mkdir "$WORK/log"
aws s3 cp "s3://$DELETION_LOG_BUCKET/deletion-log/" "$WORK/log/" --recursive --no-progress --only-show-errors
find "$WORK/log" -type f -name '*.jsonl' -exec cat {} + >"$WORK/deletion-log.jsonl"

restore_dump() {
    # 2. Pick the dump.
    if [[ -z "${BACKUP_KEY:-}" ]]; then
        # shellcheck disable=SC2016  # the backticks are JMESPath literals
        BACKUP_KEY="$(aws s3api list-objects-v2 --bucket "$BACKUP_BUCKET" --prefix weekly/ \
            --query 'sort_by(Contents || `[]`, &Key)[-1].Key' --output text)"
        [[ "$BACKUP_KEY" != None ]] || { echo "no backup under weekly/ in $BACKUP_BUCKET" >&2; exit 66; }
        STAMP="$(grep -oE '[0-9]{8}T[0-9]{6}Z' <<<"$BACKUP_KEY")"
        TAKEN="$(date -u -d "${STAMP:0:4}-${STAMP:4:2}-${STAMP:6:2} ${STAMP:9:2}:${STAMP:11:2}:${STAMP:13:2}" +%s)"
        AGE_HOURS=$((($(date -u +%s) - TAKEN) / 3600))
        # Names sort by time, so an object dated in the future would hide every real backup.
        if ((TAKEN > $(date -u +%s) + 300)); then
            echo "newest backup $BACKUP_KEY is dated in the future: not written by the backup job" >&2
            exit 67
        fi
        if ((AGE_HOURS > MAX_BACKUP_AGE_HOURS)); then
            echo "newest backup $BACKUP_KEY is ${AGE_HOURS} h old (limit $MAX_BACKUP_AGE_HOURS h): is the backup job running?" >&2
            exit 67
        fi
    fi
    aws s3 cp "s3://$BACKUP_BUCKET/$BACKUP_KEY" "$WORK/dump.age" --no-progress --only-show-errors
    step downloaded "key=$BACKUP_KEY bytes=$(wc -c <"$WORK/dump.age" | tr -d ' ')"

    # 3. Decrypt. A damaged or truncated object fails here. This does not prove who made the dump: the
    #    public key is enough to encrypt one, so step 4 does not trust its content either.
    printf '%s\n' "$AGE_IDENTITY" | age -d -i - -o "$WORK/dump" "$WORK/dump.age"
    unset AGE_IDENTITY
    rm "$WORK/dump.age"
    step decrypted

    # 4. The target.
    if [[ -z "${RESTORE_DSN:-}" ]]; then
        initdb -D "$WORK/pg" -U bootstrap --auth=trust --no-sync >/dev/null
        mkdir "$WORK/sock"
        # Unix socket only: nothing outside this container can connect.
        pg_ctl -D "$WORK/pg" -w -l "$WORK/pg.log" \
            -o "-c listen_addresses='' -c unix_socket_directories='$WORK/sock' -c fsync=off" start >/dev/null
        # `postgres` gets what it has on Supabase, not superuser: a forged dump could otherwise run
        # programs here (COPY … FROM PROGRAM) and read the private key from this container.
        RESTORE_DSN="postgresql://bootstrap@/postgres?host=$WORK/sock"
        sql -c 'CREATE ROLE postgres LOGIN CREATEROLE' -c 'ALTER DATABASE postgres OWNER TO postgres'
        RESTORE_DSN="postgresql://postgres@/postgres?host=$WORK/sock"
        TARGET=throwaway
    else
        TARGET=provided
    fi
    if [[ "$(sql -At -c "SELECT to_regclass('public.users') IS NULL AND to_regclass('public.flyway_schema_history') IS NULL")" != t ]]; then
        echo "the target already holds app tables; refusing to restore over it" >&2
        exit 68
    fi

    # 5. Restore. The grants in the dump name these roles, so they must exist; logins and passwords come
    #    from the provisioning scripts afterwards. The dump creates schema public itself. Left
    #    out, because the platform owns them and a new project brings its own: grants by supabase_admin
    #    (its default privileges, and those on extension functions, which a newer PostGIS may no longer
    #    have), comments on extensions, and PostGIS's spatial_ref_sys rows and grants. One transaction:
    #    a failed restore leaves an empty database, and the same command can run again.
    for ROLE in main_app admin_app anon authenticated service_role; do
        [[ -n "$(sql -At -c "SELECT 1 FROM pg_roles WHERE rolname = '$ROLE'")" ]] || sql -c "CREATE ROLE $ROLE NOLOGIN"
    done
    pg_restore -l "$WORK/dump" |
        grep -vE ' ACL .* supabase_admin$| COMMENT - EXTENSION | (TABLE DATA|ACL) public (TABLE )?spatial_ref_sys ' >"$WORK/toc"
    sql -c 'SET client_min_messages = warning' -c 'DROP SCHEMA IF EXISTS public CASCADE'
    if ! pg_restore -d "$RESTORE_DSN" --no-owner --single-transaction -L "$WORK/toc" "$WORK/dump" 2>"$WORK/err"; then
        # Not the whole text: DETAIL and CONTEXT quote rows.
        grep -E '^pg_restore: ' "$WORK/err" >&2
        exit 70
    fi
    rm "$WORK/dump"
    step restored "target=$TARGET superuser=$(sql -At -c 'SELECT rolsuper FROM pg_roles WHERE rolname = current_user')"
}
if [[ "${RECONCILE_ONLY:-}" == 1 ]]; then
    : "${RESTORE_DSN:?}"
    TARGET=provided
else
    restore_dump
fi

# 6. Re-apply deletions. Every entry of the log is applied, not only those after the dump: replaying
#    an old one is a no-op, and no clock has to be trusted. The dump's own deletion_log also tells
#    whether the worker's off-site copies arrive. When a row is missing there after two daily runs,
#    deletions made after the dump may be missing too, and nobody would know whose.
cat >"$WORK/load.sql" <<'SQL'
CREATE TEMP TABLE restored_deletion_log_raw (line jsonb);
\copy restored_deletion_log_raw FROM 'deletion-log.jsonl' WITH (FORMAT csv, QUOTE E'\x01', DELIMITER E'\x02')
CREATE TEMP TABLE restored_deletion_log AS
SELECT DISTINCT ON (id) id, user_id, executed_at, source, private
  FROM restored_deletion_log_raw, jsonb_to_record(line) AS t(id uuid, user_id uuid, executed_at timestamptz, source text, private boolean)
 ORDER BY id, private DESC NULLS LAST;
SELECT count(*) FROM deletion_log d
 WHERE executed_at < now() - interval '2 days' AND NOT EXISTS (SELECT 1 FROM restored_deletion_log r WHERE r.id = d.id);
SQL
UNPUBLISHED="$(cd "$WORK" && sql -1 -At -f load.sql -f "$HERE/reconcile.sql")"
echo "event=db_restore check=deletions_missing_off_site value=$UNPUBLISHED"
if [[ "$UNPUBLISHED" != 0 && "${ALLOW_INCOMPLETE_LOG:-}" != 1 ]]; then
    echo "$UNPUBLISHED deletions are missing from the off-site log: is the hard-delete worker publishing it?" >&2
    exit 69
fi
step reconciled "$(sql -At -c "SELECT format('log_entries=%s retombstoned=%s', after_state->>'log_entries', after_state->>'retombstoned')
    FROM admin_actions_log WHERE action_type = 'restore_reconciliation' ORDER BY created_at DESC LIMIT 1")"

# 7. Smoke checks (docs/04 layer 5): schema version, row counts, index health, a spatial read.
sql -At <<'SQL'
SELECT format('event=db_restore check=flyway_version value=%s', max(version::int)) FROM flyway_schema_history WHERE success;
SELECT format('event=db_restore check=rows users=%s tombstoned=%s posts=%s post_replies=%s chat_messages=%s follows=%s',
    (SELECT count(*) FROM users), (SELECT count(*) FROM users WHERE deleted_at IS NOT NULL), (SELECT count(*) FROM posts),
    (SELECT count(*) FROM post_replies), (SELECT count(*) FROM chat_messages), (SELECT count(*) FROM follows));
SELECT format('event=db_restore check=posts_within_50km_of_jakarta value=%s', count(*)) FROM posts
 WHERE ST_DWithin(display_location, ST_SetSRID(ST_MakePoint(106.8272, -6.1754), 4326)::geography, 50000);
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_index WHERE NOT indisvalid) THEN
        RAISE EXCEPTION 'invalid index after restore';
    END IF;
    IF (SELECT count(*) FROM flyway_schema_history WHERE success) = 0 OR (SELECT count(*) FROM users) = 0 THEN
        RAISE EXCEPTION 'restored database is empty';
    END IF;
END $$;
SQL
echo "event=db_restore status=ok target=$TARGET key=${BACKUP_KEY:-none} seconds=$SECONDS"
