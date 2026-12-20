#!/usr/bin/env bash
# Full backup + restore drill on this machine, with throwaway containers and keys (#534).
# Runs in CI too (ci.yml migrate-supabase-parity): a migration that adds a schema, extension or role
# the dump or the restore does not know about fails here, not on the day a restore is needed.
#
#   migrate a Supabase-like Postgres -> seed two people -> back up as backup_app -> MinIO
#   -> hard-delete one of them AFTER the dump, log it like the worker does
#   -> restore into a throwaway Postgres (the deleted person is back in the dump)
#   -> reconcile -> that person must be gone again and the other untouched.
#
# Needs Docker only; publishes no port. Usage: dev/backup/local-drill.sh [--keep]
set -Eeuo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
PREFIX="${DRILL_PREFIX:-nearyou-drill}"
NET="$PREFIX-net" PG="$PREFIX-pg" S3="$PREFIX-s3" TARGET="$PREFIX-target" IMAGE="$PREFIX-backup"
# MinIO's own images are no longer public, so the S3 server is Alpine's MinIO package.
S3_IMAGE=alpine:3.23
POSTGRES_IMAGE=postgis/postgis:17-3.5-alpine
PLATFORM=(--platform linux/amd64)

WORK="$(mktemp -d)"
cleanup() {
    docker rm -fv "$PG" "$S3" "$TARGET" >/dev/null 2>&1 || true
    docker network rm "$NET" >/dev/null 2>&1 || true
}
cleanup
[[ "${1:-}" == --keep ]] || trap 'cleanup; rm -rf "$WORK"' EXIT
fail() { echo "DRILL FAILED: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }

step "Image, network, source Postgres (PG 17, Supabase-like), MinIO"
docker build -q "${PLATFORM[@]}" -t "$IMAGE" dev/backup >/dev/null
docker network create "$NET" >/dev/null
docker run -d --name "$PG" --network "$NET" "${PLATFORM[@]}" -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=app "$POSTGRES_IMAGE" >/dev/null
docker run -d --name "$S3" --network "$NET" -e MINIO_ROOT_USER=drilluser -e MINIO_ROOT_PASSWORD=drillpassword "$S3_IMAGE" \
    sh -c 'apk add -q --no-cache minio && exec minio server /data' >/dev/null
wait_pg() {
    # The image's entrypoint restarts Postgres once after init; only the final server listens on TCP.
    for _ in $(seq 60); do
        docker exec "$1" pg_isready -q -h 127.0.0.1 -U postgres && return
        sleep 1
    done
    fail "$1 did not start"
}
wait_pg "$PG"
q() { docker exec -i "$PG" psql -U postgres -d app -X -q -v ON_ERROR_STOP=1 "$@"; }
q <dev/supabase-parity-init.sql >/dev/null
OBJECTS="SELECT 'schema ' || nspname FROM pg_namespace WHERE nspname !~ '^pg_' UNION ALL SELECT 'extension ' || extname FROM pg_extension"
q -At -c "$OBJECTS" | LC_ALL=C sort >"$WORK/before"
docker run --rm --network "$NET" -v "$PWD/backend/ktor/src/main/resources/db/migration:/flyway/sql:ro" flyway/flyway:10 \
    -url="jdbc:postgresql://$PG:5432/app" -user=postgres -password=postgres -locations=filesystem:/flyway/sql migrate | tail -1
q -At -c "$OBJECTS" | LC_ALL=C sort >"$WORK/after"

# Two things a plain Postgres lacks: on Supabase the platform owns the extensions and has granted on
# their functions, and its PostGIS is older than the image's, so a function may not exist there.
q <<'SQL'
CREATE ROLE supabase_admin SUPERUSER;
CREATE FUNCTION public.st_only_in_older_postgis() RETURNS int LANGUAGE sql AS 'SELECT 1';
ALTER FUNCTION public.st_only_in_older_postgis() OWNER TO supabase_admin;
ALTER EXTENSION postgis ADD FUNCTION public.st_only_in_older_postgis();
GRANT EXECUTE ON FUNCTION public.st_only_in_older_postgis() TO anon;
SQL

step "Backup login and throwaway keys"
DB_PASSWORD="$(openssl rand -hex 32)"
docker exec -i -e PGOPTIONS="-c backup_app.password=$DB_PASSWORD" "$PG" \
    psql -U postgres -d app -X -v ON_ERROR_STOP=1 <dev/backup/backup-role.sql
ROLE="$(q -At -c "SELECT rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls,
    (SELECT string_agg(g.rolname, ',') FROM pg_auth_members m JOIN pg_roles g ON g.oid = m.roleid WHERE m.member = b.oid)
    FROM pg_roles b WHERE rolname = 'backup_app'")"
[[ "$ROLE" == "f|pg_read_all_data" ]] || fail "backup_app has more than pg_read_all_data: $ROLE"
LATER="$(q -At -c 'BEGIN' -c 'CREATE TABLE public.added_later (id int)' \
    -c "SELECT has_table_privilege('backup_app', 'public.added_later', 'SELECT')" -c 'ROLLBACK')"
[[ "$LATER" == t ]] || fail "backup_app cannot read a table added after the role"
AGE_IDENTITY="$(docker run --rm "${PLATFORM[@]}" "$IMAGE" age-keygen 2>/dev/null | grep '^AGE-SECRET-KEY-')"
AGE_RECIPIENT="$(docker run --rm -i "${PLATFORM[@]}" "$IMAGE" age-keygen -y - <<<"$AGE_IDENTITY")"

S3_ENV=(-e "AWS_ENDPOINT_URL=http://$S3:9000" -e AWS_ACCESS_KEY_ID=drilluser -e AWS_SECRET_ACCESS_KEY=drillpassword)
s3() { docker run --rm -i --network "$NET" "${PLATFORM[@]}" "${S3_ENV[@]}" "$IMAGE" aws "$@"; }
for _ in $(seq 60); do
    docker exec "$S3" wget -q -O /dev/null http://127.0.0.1:9000/minio/health/ready 2>/dev/null && break
    sleep 1
done
s3 s3 mb s3://backups >/dev/null
s3 s3 mb s3://media >/dev/null

step "Seed: dina deletes the account after the dump, budi stays, citra deleted the Apple account"
DINA=d1a00000-0000-4000-8000-000000000001 BUDI=b0d10000-0000-4000-8000-000000000002 CITRA=c1700000-0000-4000-8000-000000000003
q -v dina="$DINA" -v budi="$BUDI" -v citra="$CITRA" <<'SQL'
INSERT INTO users (id, username, display_name, bio, email, google_id_hash, device_fingerprint_hash, date_of_birth, invite_code_prefix) VALUES
    (:'dina', 'dina_drill', 'Dina Drill', 'bio dina', 'dina@example.com', 'google-dina', 'device-dina', '1990-01-01', 'dinadril'),
    (:'budi', 'budi_drill', 'Budi Drill', 'bio budi', 'budi@example.com', 'google-budi', 'device-budi', '1991-02-02', 'budidril'),
    (:'citra', 'citra_drill', 'Citra Drill', 'bio citra', 'citra@example.com', 'google-citra', 'device-citra', '1992-03-03', 'citradri');
UPDATE users SET private_profile_opt_in = TRUE WHERE id = :'dina';
INSERT INTO posts (id, author_id, content, display_location, actual_location)
SELECT 'f0570000-0000-4000-8000-000000000001', :'dina', 'post dina', p, p
  FROM (SELECT ST_SetSRID(ST_MakePoint(106.83, -6.18), 4326)::geography AS p) loc;
INSERT INTO follows (follower_id, followee_id) VALUES (:'dina', :'budi'), (:'budi', :'dina');
INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (:'dina', :'budi'), (:'budi', :'dina');
INSERT INTO user_fcm_tokens (user_id, platform, token) VALUES (:'dina', 'android', 'fcm-dina'), (:'budi', 'android', 'fcm-budi');
INSERT INTO notifications (user_id, type) VALUES (:'dina', 'followed'), (:'budi', 'followed');
INSERT INTO login_events (user_id, event_type, ip) VALUES (:'dina', 'signin', '203.0.113.7'), (:'budi', 'signin', '203.0.113.8');
INSERT INTO refresh_tokens (id, family_id, user_id, token_hash, expires_at) VALUES
    (gen_random_uuid(), gen_random_uuid(), :'dina', 'token-dina', now() + interval '30 days'),
    (gen_random_uuid(), gen_random_uuid(), :'budi', 'token-budi', now() + interval '30 days');
INSERT INTO conversations (id, created_by) VALUES ('c0000000-0000-4000-8000-000000000001', :'budi');
INSERT INTO chat_messages (conversation_id, sender_id, embedded_post_id, embedded_post_author_id, embedded_post_snapshot) VALUES
    ('c0000000-0000-4000-8000-000000000001', :'budi', 'f0570000-0000-4000-8000-000000000001', :'dina',
     '{"content": "post dina", "authorUsername": "dina_drill", "authorDisplayName": "Dina Drill"}');
-- The 30-day grace was still running when the dump was taken.
-- budi asks for deletion too and cancels after the dump, which the dump cannot know.
INSERT INTO deletion_requests (user_id, scheduled_hard_delete_at, source) VALUES
    (:'dina', now() + interval '1 hour', 'user'), (:'budi', now() - interval '1 minute', 'user'),
    (:'citra', now() - interval '1 minute', 'apple_s2s_account_delete');
-- An older deletion, already in the dump and in the off-site log.
INSERT INTO deletion_log (id, user_id, executed_at, source) VALUES
    ('10900000-0000-4000-8000-000000000000', gen_random_uuid(), now() - interval '3 days', 'user');
SQL

BACKUP_ENV=(-e "PGHOST=$PG" -e PGDATABASE=app -e PGUSER=backup_app -e "PGPASSWORD=$DB_PASSWORD"
    -e "AGE_RECIPIENT=$AGE_RECIPIENT" -e BACKUP_ENV=drill -e BACKUP_BUCKET=backups)
run_backup() { docker run --rm --network "$NET" "${PLATFORM[@]}" "${S3_ENV[@]}" "${BACKUP_ENV[@]}" "$@" "$IMAGE" /backup/backup.sh; }

step "backup_app cannot write"
if docker run --rm --network "$NET" "${PLATFORM[@]}" "${BACKUP_ENV[@]}" "$IMAGE" \
    psql -X -c "UPDATE users SET bio = 'x'" 2>"$WORK/err"; then fail "backup_app could write"; fi
grep -o 'permission denied for table users' "$WORK/err"

step "A dump that fails uploads nothing"
if run_backup -e PGPASSWORD=wrong 2>/dev/null; then fail "a failed pg_dump reported success"; fi
[[ "$(s3 s3 ls s3://backups --recursive | wc -l | tr -d ' ')" == 0 ]] || fail "a failed backup left an object"
# A database without the schema `private`: the dump must fail, not leave it out.
q -c 'CREATE DATABASE partial'
docker exec "$PG" psql -U postgres -d partial -X -q -c 'CREATE EXTENSION postgis'
if run_backup -e PGDATABASE=partial 2>"$WORK/err"; then fail "a dump without one of the schemas passed"; fi
grep -o 'no matching schemas were found' "$WORK/err"
[[ "$(s3 s3 ls s3://backups --recursive | wc -l | tr -d ' ')" == 0 ]] || fail "a partial backup left an object"
echo "no object in the bucket"

step "Backup: pg_dump | age -> S3"
run_backup
KEY="$(s3 s3api list-objects-v2 --bucket backups --prefix weekly/ --query 'Contents[0].Key' --output text)"
HEADER="$(s3 s3api get-object --bucket backups --key "$KEY" --range bytes=0-20 /dev/stderr 2>&1 >/dev/null)"
[[ "$HEADER" == "age-encryption.org/v1" ]] || fail "the object is not age-encrypted"
echo "object header: age-encryption.org/v1 (ciphertext)"

step "Retention prefixes: every run weekly, the first run of a month monthly, that of January yearly"
s3 s3 mb s3://tiers >/dev/null
for DAY in 20260107 20260207 20260208; do run_backup -e BACKUP_BUCKET=tiers -e "BACKUP_STAMP=${DAY}T190000Z" >/dev/null; done
TIERS="$(s3 s3api list-objects-v2 --bucket tiers --query 'Contents[].Key' --output text | tr '\t' '\n' |
    sed -E 's|/nearyou-drill-([0-9]{8})T.*| \1|' | LC_ALL=C sort | paste -sd, -)"
echo "$TIERS"
[[ "$TIERS" == "monthly 20260107,monthly 20260207,weekly 20260107,weekly 20260207,weekly 20260208,yearly 20260107" ]] || fail "wrong prefixes"

step "After the dump: dina turns public and is hard-deleted, the worker's log object lands in the other bucket"
OLD_LINE="{\"id\":\"10900000-0000-4000-8000-000000000000\",\"user_id\":\"10900000-0000-4000-8000-00000000000a\",\"executed_at\":\"2026-01-01T00:00:00Z\",\"source\":\"user\"}"
LOG_LINE="{\"id\":\"10900000-0000-4000-8000-000000000001\",\"user_id\":\"$DINA\",\"executed_at\":\"$(date -u +%Y-%m-%dT%H:%M:%SZ)\",\"source\":\"user\"}"
# Two objects holding the same entry: the worker republishes a trailing window on every run.
# The first one is from before the log carried `private`, so the restore has to take the second.
printf '%s\n' "$OLD_LINE" "$LOG_LINE" | s3 s3 cp - "s3://media/deletion-log/2026/01/01/run.jsonl"
printf '%s\n' "$OLD_LINE" "${LOG_LINE%\}},\"private\":false}" | s3 s3 cp - "s3://media/deletion-log/2026/01/02/run.jsonl"

RESTORE_ENV=(-e "AGE_IDENTITY=$AGE_IDENTITY" -e BACKUP_BUCKET=backups -e DELETION_LOG_BUCKET=media)
run_restore() { docker run --rm --network "$NET" "${PLATFORM[@]}" "${S3_ENV[@]}" "${RESTORE_ENV[@]}" "$@" "$IMAGE" /backup/restore-reconcile.sh; }

step "Drill mode: restore into a throwaway Postgres inside the container"
run_restore | tee "$WORK/out"
grep -q 'target=throwaway superuser=f' "$WORK/out" || fail "the throwaway restore ran as superuser"

step "Restore into an empty server, then check the people"
docker run -d --name "$TARGET" --network "$NET" "${PLATFORM[@]}" -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=app "$POSTGRES_IMAGE" >/dev/null
wait_pg "$TARGET"
DSN="postgresql://postgres:postgres@$TARGET:5432/app"
t() { docker exec -i "$TARGET" psql -U postgres -d app -X -q -v ON_ERROR_STOP=1 "$@"; }
# On Supabase the restoring role does not own the extensions, so it cannot comment on them. And public
# is already gone, as after a first attempt that failed.
t <<'SQL'
DROP SCHEMA public CASCADE;
CREATE SCHEMA drill;
CREATE FUNCTION drill.like_supabase() RETURNS event_trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_event_trigger_ddl_commands() WHERE object_type = 'extension') THEN
        RAISE EXCEPTION 'must be owner of extension';
    END IF;
END $$;
CREATE EVENT TRIGGER like_supabase ON ddl_command_end WHEN TAG IN ('COMMENT') EXECUTE FUNCTION drill.like_supabase();
SQL
run_restore -e "RESTORE_DSN=$DSN"
ADDED="$(LC_ALL=C comm -13 "$WORK/before" "$WORK/after")"
MISSING="$(t -At -c "$OBJECTS" | LC_ALL=C sort | LC_ALL=C comm -13 - <(echo "$ADDED"))"
[[ -n "$ADDED" && -z "$MISSING" ]] || fail "a migration added these, and the dump leaves them out (see backup.sh): $MISSING"
echo "schemas and extensions the migrations add, all restored: $(paste -sd, - <<<"$ADDED")"
echo "--- source database (dina still live there: the dump holds her data)"
PEOPLE="SELECT username, display_name, email, date_of_birth, deleted_at IS NOT NULL AS tombstoned FROM users WHERE id IN ('$DINA', '$BUDI') ORDER BY id DESC"
q -c "$PEOPLE"
echo "--- restored and reconciled"
t -c "$PEOPLE"
LEFT="$(t -At -v dina="$DINA" <<'SQL'
SELECT count(*) FROM (
    SELECT 1 FROM follows WHERE :'dina' IN (follower_id, followee_id)
    UNION ALL SELECT 1 FROM user_blocks WHERE :'dina' IN (blocker_id, blocked_id)
    UNION ALL SELECT 1 FROM user_fcm_tokens WHERE user_id = :'dina'
    UNION ALL SELECT 1 FROM notifications WHERE user_id = :'dina'
    UNION ALL SELECT 1 FROM login_events WHERE user_id = :'dina'
    UNION ALL SELECT 1 FROM refresh_tokens WHERE user_id = :'dina'
    UNION ALL SELECT 1 FROM deletion_requests WHERE user_id = :'dina' AND executed_at IS NULL
    UNION ALL SELECT 1 FROM chat_messages WHERE embedded_post_snapshot::text ILIKE '%dina_drill%' OR embedded_post_snapshot::text ILIKE '%dina drill%'
    UNION ALL SELECT 1 FROM users WHERE id = :'dina' AND (deleted_at IS NULL OR username NOT LIKE 'deleted_user_%' OR display_name <> 'Akun Dihapus'
        OR coalesce(bio, email, google_id_hash, device_fingerprint_hash) IS NOT NULL OR date_of_birth <> '1900-01-01' OR invite_code_prefix = 'dinadril'
        OR private_profile_opt_in) -- private in the dump, public when deleted
) leftovers;
SQL
)"
[[ "$LEFT" == 0 ]] || fail "$LEFT traces of the deleted person survived the reconcile"
echo "traces of dina left: 0"
KEPT="$(t -At -v budi="$BUDI" <<'SQL'
SELECT (SELECT count(*) FROM users WHERE id = :'budi' AND deleted_at IS NULL AND email = 'budi@example.com')
     + (SELECT count(*) FROM refresh_tokens WHERE user_id = :'budi') + (SELECT count(*) FROM login_events WHERE user_id = :'budi')
     + (SELECT count(*) FROM notifications WHERE user_id = :'budi') + (SELECT count(*) FROM user_fcm_tokens WHERE user_id = :'budi')
     + (SELECT count(*) FROM posts WHERE content = 'post dina') + (SELECT count(*) FROM chat_messages)
     + (SELECT count(*) FROM deletion_log);
SQL
)"
[[ "$KEPT" == 9 ]] || fail "expected 9 rows to be kept, found $KEPT"
echo "kept: budi's account, session, notification and push token, dina's post (anonymised), the chat message, both deletion_log rows"

[[ "$(t -At -c "SELECT scheduled_hard_delete_at > now() + interval '29 days' FROM deletion_requests WHERE user_id = '$BUDI'")" == t ]] ||
    fail "budi's cancelled request is due: the worker would delete the account"
echo "budi's request starts its 30 days again, so the worker does not delete the account"
[[ "$(t -At -c "SELECT scheduled_hard_delete_at < now() FROM deletion_requests WHERE user_id = '$CITRA'")" == t ]] ||
    fail "citra's Apple request has no grace period and must stay due"
AUDIT="$(t -At -c "SELECT count(*) FROM admin_actions_log WHERE action_type = 'restore_reconciliation'
    AND admin_id = '54b53072-540e-3eb8-b8e9-343e71f28176' AND after_state = '{\"log_entries\": 2, \"retombstoned\": 1}'")"
[[ "$AUDIT" == 1 ]] || fail "the restore left no audit row"
echo "citra's Apple request stays due; the restore is in the audit log"

step "The restored runtime role still has its grants"
t -x <dev/scripts/main-app-role-check.sql | grep -E '^ok'
[[ "$(t -At -x <dev/scripts/main-app-role-check.sql | grep '^ok|')" == "ok|t" ]] || fail "main_app grants differ after the restore"

step "Replay only: a database restored by other means (Supabase's daily backup) has dina live again"
t -v dina="$DINA" <<'SQL'
UPDATE users SET deleted_at = NULL, email = 'dina@example.com' WHERE id = :'dina';
ALTER TABLE users ADD CONSTRAINT drill_refuse CHECK (display_name <> 'Akun Dihapus') NOT VALID;
SQL
if run_restore -e "RESTORE_DSN=$DSN" -e RECONCILE_ONLY=1 >"$WORK/out" 2>&1; then fail "a failed replay reported success"; fi
grep -o 'violates check constraint "drill_refuse"' "$WORK/out"
if grep -E "$DINA|dina@|Dina" "$WORK/out"; then fail "an error message shows a person's row"; fi
# And if the replay leaves the account live for whatever reason, the last check refuses the database.
t <<'SQL'
ALTER TABLE users DROP CONSTRAINT drill_refuse;
CREATE FUNCTION drill.keep_live() RETURNS trigger LANGUAGE plpgsql AS 'BEGIN NEW.deleted_at := NULL; RETURN NEW; END';
CREATE TRIGGER drill_keep_live BEFORE UPDATE ON users FOR EACH ROW EXECUTE FUNCTION drill.keep_live();
SQL
if run_restore -e "RESTORE_DSN=$DSN" -e RECONCILE_ONLY=1 >"$WORK/out" 2>&1; then fail "a live deleted account passed"; fi
grep -o 'reconciliation left a deleted account live' "$WORK/out"
t -c 'DROP TRIGGER drill_keep_live ON users'
run_restore -e "RESTORE_DSN=$DSN" -e RECONCILE_ONLY=1
[[ "$(t -At -c "SELECT deleted_at IS NOT NULL AND email IS NULL FROM users WHERE id = '$DINA'")" == t ]] || fail "the replay left dina live"
echo "dina is gone again"

step "Guards"
if run_restore -e "RESTORE_DSN=$DSN" 2>"$WORK/err"; then fail "restored over an existing database"; fi
grep -o 'refusing to restore over it' "$WORK/err"
if run_restore -e BACKUP_BUCKET=tiers 2>"$WORK/err"; then fail "a stale backup passed"; fi
grep -o 'is the backup job running?' "$WORK/err"
OTHER="$(docker run --rm "${PLATFORM[@]}" "$IMAGE" age-keygen 2>/dev/null | grep '^AGE-SECRET-KEY-')"
if run_restore -e "AGE_IDENTITY=$OTHER" 2>"$WORK/err"; then fail "another key decrypted the backup"; fi
grep -o 'no identity matched any of the recipients' "$WORK/err"
docker run --rm --network "$NET" "${PLATFORM[@]}" "${S3_ENV[@]}" "$IMAGE" sh -ec "aws s3 cp --only-show-errors s3://backups/$KEY /tmp/d
    truncate -s 40000 /tmp/d && aws s3 cp --only-show-errors /tmp/d s3://backups/broken/truncated.dump.age"
if run_restore -e BACKUP_KEY=broken/truncated.dump.age 2>"$WORK/err"; then fail "a truncated backup restored"; fi
grep -oE 'unexpected EOF|last chunk is empty|failed to decrypt[^"]*' "$WORK/err" | head -1
FUTURE="weekly/nearyou-drill-29990101T000000Z.dump.age"
s3 s3 cp --only-show-errors "s3://backups/$KEY" "s3://backups/$FUTURE"
if run_restore 2>"$WORK/err"; then fail "an object dated in the future was restored"; fi
grep -o 'is dated in the future' "$WORK/err"
s3 s3 rm --only-show-errors "s3://backups/$FUTURE"
if run_restore -e DELETION_LOG_BUCKET=no-such-bucket >"$WORK/out" 2>"$WORK/err"; then fail "an unreadable off-site log passed"; fi
grep -o 'NoSuchBucket' "$WORK/err"
[[ "$(grep -c 'step=' "$WORK/out" || true)" == 0 ]] || fail "data was handled before the off-site log was read"
if run_restore -e DELETION_LOG_BUCKET=backups 2>"$WORK/err"; then fail "a missing off-site log passed"; fi
grep -o 'is the hard-delete worker publishing it?' "$WORK/err"
run_restore -e DELETION_LOG_BUCKET=backups -e ALLOW_INCOMPLETE_LOG=1 | grep 'status=ok'

echo
echo "DRILL PASSED"
