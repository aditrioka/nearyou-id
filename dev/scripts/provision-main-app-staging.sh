#!/usr/bin/env bash
# Provision the `main_app` login on staging Supabase (#657, database-role-separation).
#
# The main API pool connects as `main_app`, a role that owns nothing: no DDL, no
# `session_replication_role`, no UPDATE/DELETE on admin_actions_log. Its GRANTs and default
# privileges are in Flyway (V47, which creates the role NOLOGIN when absent); this script adds
# what Flyway must not hold, the login and its password, and the slot the service binds.
#
# WHAT it does (idempotent, safe to re-run):
#   1. Creates `staging-main-app-db-password` from `openssl rand -hex 32` when the slot is absent
#      (piped; never printed, in argv or on disk). An existing password is kept.
#   2. Adds a `staging-main-app-db-connection-string` version (creating the slot when absent):
#      postgresql://main_app:<password>@<staging-db-url host:port/db>?sslmode=require,
#      composed in a pipe straight from the password slot. The deploy binds it as
#      MAIN_APP_DB_CONNECTION_STRING.
#   3. Creates the migrate SA `nearyou-migrate-staging` when absent and grants it secretAccessor
#      on the owner slots (staging-db-url/user/password) and the main_app password slot. The
#      deploy's migrate job and the owner-slot dev scripts (this one, provision-admin-app-staging.sh,
#      promote-staging-user.sh) run as it. The Cloud Run runtime SA gets secretAccessor on the
#      connection-string slot only.
#   4. Runs a one-shot Cloud Run Job (postgres:16-alpine) as the migrate SA and the migrator role
#      (`postgres`, the staging-db-* slots) that CREATEs `main_app` LOGIN with the slot's password, or ALTERs an
#      existing one (e.g. created NOLOGIN by V47) to LOGIN with it. A failure re-raises with
#      its SQLSTATE only, and psql runs with SHOW_CONTEXT=never, so no error echoes the statement.
#
# WHAT it does NOT do: grants (V47 owns them), touch admin_app, or deploy. Order versus the V47
# migrate job does not matter: both create the role only when absent.
#
# WHO can run it: secretmanager.admin (create slots, add versions, IAM), iam.serviceAccountAdmin
# and iam.serviceAccountUser (create the migrate SA, run a job as it) and run.developer on
# nearyou-staging. Supabase's direct host is IPv6-only, hence the Cloud Run Job.
#
# After the first deploy that runs the migrate job as this SA (the #657 merge), revoke the runtime
# SA's access to the owner password: docs/10-Setup-Checklist.md § staging-db-password. Not before:
# the revision serving until then still binds DB_PASSWORD.
#
# Verify afterwards with the rolled-back smoke in
# openspec/changes/archive/2026-12-15-db-runtime-role-split/design.md D7 (no password handling).
# Production: deferred to the production bootstrap (Bucket 2); same script with PROJECT_OVERRIDE
# and unprefixed slot names once that project exists.

set -euo pipefail

PROJECT="${PROJECT_OVERRIDE:-nearyou-staging}"
REGION="${REGION_OVERRIDE:-asia-southeast1}"
JOB_NAME="dev-provision-main-app"
RUNTIME_SA="${RUNTIME_SA_OVERRIDE:-nearyou-api-staging@${PROJECT}.iam.gserviceaccount.com}"
MIGRATE_SA="nearyou-migrate-staging@${PROJECT}.iam.gserviceaccount.com"
MIGRATE_SA_NAME="${MIGRATE_SA%%@*}"

PASSWORD_SLOT="${PASSWORD_SLOT:-staging-main-app-db-password}"
CONNECTION_SLOT="${CONNECTION_SLOT:-staging-main-app-db-connection-string}"
URL_SLOT="${URL_SLOT:-staging-db-url}"
USER_SLOT="${USER_SLOT:-staging-db-user}"
MIGRATOR_PASSWORD_SLOT="${MIGRATOR_PASSWORD_SLOT:-staging-db-password}"

if [[ "${1:-}" == "--help" || "${1:-}" == "-h" ]]; then
    sed -n '2,/^$/p' "$0" | sed 's/^# \?//'
    exit 0
fi

slot_exists() { gcloud secrets describe "$1" --project="$PROJECT" >/dev/null 2>&1; }

echo "==> Provision main_app login (project $PROJECT, region $REGION)"

# 1. Password slot: create once, keep forever (rotation = a new version + re-run).
if slot_exists "$PASSWORD_SLOT"; then
    echo "==> $PASSWORD_SLOT exists: keeping the current password"
else
    echo "==> Creating $PASSWORD_SLOT (random 32-byte hex)"
    openssl rand -hex 32 | tr -d '\n' |
        gcloud secrets create "$PASSWORD_SLOT" --project="$PROJECT" \
            --replication-policy=automatic --data-file=- --quiet >/dev/null
fi

# The migrator DSN (no password in it; PGPASSWORD comes from its slot inside the job).
DB_URL="$(gcloud secrets versions access latest --secret="$URL_SLOT" --project="$PROJECT")"
DB_USER="$(gcloud secrets versions access latest --secret="$USER_SLOT" --project="$PROJECT")"
HOST_PORT_DB="$(printf '%s' "$DB_URL" | sed -E 's|^jdbc:postgresql://([^?]+).*|\1|')"
if [[ "$HOST_PORT_DB" == "$DB_URL" || "$HOST_PORT_DB" != *:*/* ]]; then
    echo "ERROR: $URL_SLOT is not a jdbc:postgresql://host:port/db URL" >&2
    exit 2
fi
MIGRATOR_DSN="postgresql://${DB_USER}@${HOST_PORT_DB}?sslmode=require"

# 2. Connection-string slot: composed in a pipe so the password never lands in a variable,
#    argv or a file. A new version every run keeps it in sync after a password rotation.
#    A failed read inside that pipe would still store a broken version, so read once first
#    (only its length leaves the pipe).
PASSWORD_LENGTH="$(gcloud secrets versions access latest --secret="$PASSWORD_SLOT" --project="$PROJECT" | tr -d '\n' | wc -c | tr -d ' ')"
if [[ "$PASSWORD_LENGTH" -lt 32 ]]; then
    echo "ERROR: $PASSWORD_SLOT is unreadable or shorter than 32 characters" >&2
    exit 2
fi
compose_connection_string() {
    printf 'postgresql://main_app:'
    gcloud secrets versions access latest --secret="$PASSWORD_SLOT" --project="$PROJECT" | tr -d '\n'
    printf '@%s?sslmode=require' "$HOST_PORT_DB"
}
if slot_exists "$CONNECTION_SLOT"; then
    echo "==> Adding a $CONNECTION_SLOT version"
    compose_connection_string |
        gcloud secrets versions add "$CONNECTION_SLOT" --project="$PROJECT" --data-file=- --quiet >/dev/null
else
    echo "==> Creating $CONNECTION_SLOT"
    compose_connection_string |
        gcloud secrets create "$CONNECTION_SLOT" --project="$PROJECT" \
            --replication-policy=automatic --data-file=- --quiet >/dev/null
fi

# 3. The migrate SA reads the owner slots and the main_app password (the job below and the deploy's
#    migrate job); the runtime SA reads the connection string only. gcloud checks the bindings when
#    a job is created.
if ! gcloud iam service-accounts describe "$MIGRATE_SA" --project="$PROJECT" >/dev/null 2>&1; then
    echo "==> Creating service account $MIGRATE_SA"
    gcloud iam service-accounts create "$MIGRATE_SA_NAME" --project="$PROJECT" \
        --display-name="Flyway migrate job and owner-slot dev jobs (#657)" --quiet >/dev/null
fi
for SLOT in "$URL_SLOT" "$USER_SLOT" "$MIGRATOR_PASSWORD_SLOT" "$PASSWORD_SLOT"; do
    echo "==> secretAccessor on $SLOT for $MIGRATE_SA"
    gcloud secrets add-iam-policy-binding "$SLOT" --project="$PROJECT" \
        --member="serviceAccount:$MIGRATE_SA" --role=roles/secretmanager.secretAccessor \
        --quiet >/dev/null
done
echo "==> secretAccessor on $CONNECTION_SLOT for $RUNTIME_SA"
gcloud secrets add-iam-policy-binding "$CONNECTION_SLOT" --project="$PROJECT" \
    --member="serviceAccount:$RUNTIME_SA" --role=roles/secretmanager.secretAccessor \
    --quiet >/dev/null

# 4. CREATE or ALTER the login. The password reaches the server only as a session setting
#    (PGOPTIONS from the job's secret env) and is read with current_setting() inside the DO block.
SQL=$(cat <<'PROVISION_SQL'
DO $do$
DECLARE
  pw text := current_setting('main_app.password');
BEGIN
  IF length(pw) < 32 THEN
    RAISE EXCEPTION 'main_app password from the slot is too short';
  END IF;
  BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'main_app') THEN
      EXECUTE format('CREATE ROLE main_app LOGIN PASSWORD %L', pw);
    ELSE
      EXECUTE format('ALTER ROLE main_app WITH LOGIN PASSWORD %L', pw);
    END IF;
  EXCEPTION WHEN OTHERS THEN
    -- The failed statement carries the password: re-raise with the SQLSTATE only, so neither
    -- the client nor the server log gets its text.
    RAISE EXCEPTION 'main_app login provisioning failed (SQLSTATE %)', SQLSTATE;
  END;
END
$do$;
SELECT 'main_app login provisioned' AS status,
       rolcanlogin, rolsuper, rolcreaterole, rolbypassrls
  FROM pg_roles WHERE rolname = 'main_app';
PROVISION_SQL
)
if [[ "$MIGRATOR_DSN" == *"~"* || "$SQL" == *"~"* ]]; then
    echo "ERROR: '~' in the DSN or SQL collides with the env-vars delimiter" >&2
    exit 3
fi

gcloud run jobs delete "$JOB_NAME" --region="$REGION" --project="$PROJECT" --quiet 2>/dev/null || true
echo "==> Creating one-shot Cloud Run Job $JOB_NAME"
# A new SA's bindings can take a minute to propagate: retry the create a few times.
for ATTEMPT in 1 2 3 4 5 6; do
    if gcloud run jobs create "$JOB_NAME" \
        --image=postgres:16-alpine \
        --region="$REGION" \
        --project="$PROJECT" \
        --service-account="$MIGRATE_SA" \
        --command=sh \
        --args="-c" \
        --args="PGOPTIONS=\"-c main_app.password=\$MAIN_APP_PW\" psql \"\$DSN\" -v ON_ERROR_STOP=1 -v SHOW_CONTEXT=never -v VERBOSITY=terse -c \"\$SQL\"" \
        --set-secrets="MAIN_APP_PW=$PASSWORD_SLOT:latest,PGPASSWORD=$MIGRATOR_PASSWORD_SLOT:latest" \
        --set-env-vars="^~^DSN=$MIGRATOR_DSN~SQL=$SQL" \
        --max-retries=0 \
        --task-timeout=120s \
        --quiet >/dev/null; then
        break
    fi
    if [[ $ATTEMPT -eq 6 ]]; then
        echo "ERROR: could not create $JOB_NAME (secret bindings for $MIGRATE_SA?)" >&2
        exit 4
    fi
    echo "    job create refused (attempt $ATTEMPT), retrying in 20s"
    sleep 20
done

echo "==> Executing (waits for completion)"
STATUS=0
gcloud run jobs execute "$JOB_NAME" --region="$REGION" --project="$PROJECT" --wait --quiet >/dev/null 2>&1 || STATUS=$?
gcloud logging read "resource.type=cloud_run_job AND resource.labels.job_name=$JOB_NAME" \
    --limit=20 --project="$PROJECT" --format="value(textPayload)" --freshness=5m |
    grep -E "provisioned|ERROR|FATAL|rol" | head -10 || true
gcloud run jobs delete "$JOB_NAME" --region="$REGION" --project="$PROJECT" --quiet >/dev/null 2>&1 || true
if [[ $STATUS -ne 0 ]]; then
    echo "ERROR: the provisioning job failed (see the log lines above)" >&2
    exit 4
fi

echo "==> DONE. main_app can log in; deploy-staging binds $CONNECTION_SLOT as MAIN_APP_DB_CONNECTION_STRING."
