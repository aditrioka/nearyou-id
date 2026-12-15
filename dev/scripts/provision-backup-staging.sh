#!/usr/bin/env bash
# Provision the database backup + restore-drill jobs on staging (#534, database-backup).
# Runbook: dev/docs/backup-restore.md.
#
# BEFORE running it, in the Cloudflare dashboard (runbook § One-time setup): create the private R2
# bucket `nearyou-backups-staging` with its lifecycle and lock rules, and two R2 API tokens: one that
# writes to that bucket, one that only reads it and the deletion log. This script asks for their values.
#
# WHAT it does (idempotent, safe to re-run; re-run it after any change under dev/backup/):
#   1. Builds dev/backup/ for linux/amd64 and pushes it to Artifact Registry. Needs Docker running.
#   2. Creates the secret slots that are absent and keeps the ones that exist:
#        staging-r2-backup-access-key-id, staging-r2-backup-secret-access-key            (hidden prompt)
#        staging-r2-backup-read-access-key-id, staging-r2-backup-read-secret-access-key  (hidden prompt)
#        staging-backup-app-db-password                                        (openssl rand)
#        staging-backup-age-private-key                                        (age-keygen)
#      Values go through pipes: never printed, in argv or on disk.
#      A RE-RUN NEVER REPLACES THE AGE KEY: every earlier backup can be read with that key only. The
#      script only ever creates the slot and has no command that adds a version to it, so if the slot
#      exists but could not be seen, creating it fails and the script stops.
#   3. Creates two service accounts, so that no single job can both write and read backups:
#        nearyou-backup-staging   writing R2 token + backup_app password. Cannot decrypt.
#        nearyou-restore-staging  reading R2 token + age private key. No database password, no write.
#   4. Runs a one-shot Cloud Run Job as the migrate SA that creates the `backup_app` login
#      (dev/backup/backup-role.sql): read-only through pg_read_all_data, no write, no DDL.
#   5. Deploys the jobs nearyou-backup-staging and nearyou-backup-verify-staging.
#   6. Creates or updates their Cloud Scheduler triggers: backup every Sunday 02:00 WIB, verify on
#      the 1st of the month 03:00 WIB. Skipped with --no-schedule.
#
# With --drill it does none of that: it runs the backup job, then the verify job, and prints their
# log lines with the timings. Nothing is restored into staging; the verify job restores into a
# throwaway Postgres inside its own container.
#
# COST: R2 stays in its free tier. Google Cloud: six secret versions ($0.06 each a month), two
# Scheduler jobs ($0.10 each a month; the three free ones are taken), image storage: about $0.60 a
# month in all. --no-schedule saves the $0.20.
#
# WHO can run it: Owner on nearyou-staging, or secretmanager.admin, iam.serviceAccountAdmin,
# iam.serviceAccountUser, run.admin, cloudscheduler.admin and artifactregistry.writer.
#
# Usage: dev/scripts/provision-backup-staging.sh [--no-schedule | --drill]

set -euo pipefail

PROJECT="${PROJECT_OVERRIDE:-nearyou-staging}"
REGION="${REGION_OVERRIDE:-asia-southeast1}"
ENV_NAME=staging
BACKUP_BUCKET="${BACKUP_BUCKET_OVERRIDE:-nearyou-backups-staging}"

BACKUP_JOB="nearyou-backup-$ENV_NAME"
VERIFY_JOB="nearyou-backup-verify-$ENV_NAME"
ROLE_JOB="dev-provision-backup-app"
IMAGE_PATH="$REGION-docker.pkg.dev/$PROJECT/nearyou-backend/nearyou-backup"

SA_DOMAIN="$PROJECT.iam.gserviceaccount.com"
BACKUP_SA="nearyou-backup-$ENV_NAME@$SA_DOMAIN"
RESTORE_SA="nearyou-restore-$ENV_NAME@$SA_DOMAIN"
MIGRATE_SA="nearyou-migrate-$ENV_NAME@$SA_DOMAIN"
INVOKER_SA="scheduler-invoker-$ENV_NAME@$SA_DOMAIN"

R2_ID_SLOT=staging-r2-backup-access-key-id
R2_SECRET_SLOT=staging-r2-backup-secret-access-key
R2_READ_ID_SLOT=staging-r2-backup-read-access-key-id
R2_READ_SECRET_SLOT=staging-r2-backup-read-secret-access-key
DB_PASSWORD_SLOT=staging-backup-app-db-password
AGE_SLOT=staging-backup-age-private-key
# The API writes the deletion log into its own bucket, with the token it already has.
LOG_BUCKET_SLOT=staging-r2-bucket-name

SCHEDULE=true
DRILL=false
case "${1:-}" in
    '') ;;
    --no-schedule) SCHEDULE=false ;;
    --drill) DRILL=true ;;
    -h|--help) sed -n '2,/^$/p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown argument: $1 (see --help)" >&2; exit 64 ;;
esac

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
gc() { gcloud "$@" --project="$PROJECT" --quiet; }
slot_exists() { gc secrets describe "$1" >/dev/null 2>&1; }
read_slot() { gc secrets versions access latest --secret="$1"; }

job_logs() {
    gc logging read "resource.type=cloud_run_job AND resource.labels.job_name=$1" \
        --limit=40 --order=asc --format='value(textPayload)' --freshness=20m
}

if $DRILL; then
    for JOB in "$BACKUP_JOB" "$VERIFY_JOB"; do
        echo "==> Executing $JOB (waits for completion)"
        STATUS=0
        gc run jobs execute "$JOB" --region="$REGION" --wait >/dev/null 2>&1 || STATUS=$?
        sleep 15 # log ingestion
        job_logs "$JOB" | grep -E 'event=|error|ERROR|FATAL|refus' || true
        [[ $STATUS -eq 0 ]] || { echo "ERROR: $JOB failed" >&2; exit 4; }
    done
    exit 0
fi

echo "==> 1/6 Image"
docker info >/dev/null 2>&1 || { echo "Docker is not running" >&2; exit 1; }
[[ -z "$(git status --porcelain -- dev/backup)" ]] || { echo "dev/backup has uncommitted changes" >&2; exit 1; }
IMAGE="$IMAGE_PATH:$(git log -1 --format=%h --abbrev=12 -- dev/backup)"
gcloud auth print-access-token | docker login -u oauth2accesstoken --password-stdin "https://$REGION-docker.pkg.dev" >/dev/null
docker build --platform linux/amd64 -t "$IMAGE" dev/backup
docker push --quiet "$IMAGE"

echo "==> 2/6 Secret slots"
create_slot() { gc secrets create "$1" --replication-policy=automatic --data-file=- >/dev/null; }
# A new SA and its bindings can take a minute to be usable.
retry() {
    local attempt
    for attempt in 1 2 3 4 5; do
        "$@" >/dev/null 2>&1 && return
        echo "    refused (attempt $attempt), retrying in 20s"
        sleep 20
    done
    "$@" >/dev/null # shows the error
}
age_key_reminder() {
    echo
    echo "IMPORTANT: save the new age private key in your password manager too. Without it no backup"
    echo "can be read if this Google Cloud project is lost. This puts it on the clipboard, not the screen:"
    echo "  gcloud secrets versions access latest --secret=$AGE_SLOT --project=$PROJECT | pbcopy"
    echo "Once it is saved, clear the clipboard (and the history of a clipboard manager, if you use one):"
    echo "  pbcopy </dev/null"
    echo
}
prompt_slot() { # slot, label, expected length
    if slot_exists "$1"; then echo "    $1 exists, kept"; return; fi
    local value
    read -rsp "    $2 (hidden): " value; echo
    [[ ${#value} -eq $3 ]] || { echo "expected $3 characters, got ${#value}" >&2; exit 2; }
    printf '%s' "$value" | create_slot "$1"
    echo "    $1 created"
}
prompt_slot "$R2_ID_SLOT" "Backup token (read & write): Access Key ID" 32
prompt_slot "$R2_SECRET_SLOT" "Backup token (read & write): Secret Access Key" 64
prompt_slot "$R2_READ_ID_SLOT" "Restore token (read only): Access Key ID" 32
prompt_slot "$R2_READ_SECRET_SLOT" "Restore token (read only): Secret Access Key" 64
if slot_exists "$DB_PASSWORD_SLOT"; then
    echo "    $DB_PASSWORD_SLOT exists, kept"
else
    openssl rand -hex 32 | tr -d '\n' | create_slot "$DB_PASSWORD_SLOT"
    echo "    $DB_PASSWORD_SLOT created"
fi
NEW_AGE_KEY=false
if slot_exists "$AGE_SLOT"; then
    echo "    $AGE_SLOT exists, kept"
else
    # Checked before the slot is created, so a failed keygen cannot leave an empty slot behind.
    AGE_IDENTITY="$(docker run --rm --platform linux/amd64 "$IMAGE" age-keygen 2>/dev/null | grep '^AGE-SECRET-KEY-')"
    printf '%s' "$AGE_IDENTITY" | create_slot "$AGE_SLOT"
    unset AGE_IDENTITY
    NEW_AGE_KEY=true
    echo "    $AGE_SLOT created"
    age_key_reminder # here as well as at the end: a later step may fail, and the re-run finds the slot
fi
AGE_RECIPIENT="$(read_slot "$AGE_SLOT" | docker run --rm -i --platform linux/amd64 "$IMAGE" age-keygen -y -)"
[[ "$AGE_RECIPIENT" == age1* ]] || { echo "ERROR: $AGE_SLOT does not hold an age identity" >&2; exit 2; }
echo "    age public key: $AGE_RECIPIENT"

echo "==> 3/6 Service accounts"
for SA in "$BACKUP_SA" "$RESTORE_SA"; do
    gc iam service-accounts describe "$SA" >/dev/null 2>&1 ||
        gc iam service-accounts create "${SA%%@*}" --display-name="Database backup: ${SA%%@*} (#534)" >/dev/null
done
allow() { # service account, slots…
    local sa="$1"; shift
    local slot
    for slot in "$@"; do
        retry gc secrets add-iam-policy-binding "$slot" --member="serviceAccount:$sa" --role=roles/secretmanager.secretAccessor
        echo "    $slot -> ${sa%%@*}"
    done
}
allow "$BACKUP_SA" "$R2_ID_SLOT" "$R2_SECRET_SLOT" "$DB_PASSWORD_SLOT"
allow "$RESTORE_SA" "$R2_READ_ID_SLOT" "$R2_READ_SECRET_SLOT" "$AGE_SLOT"
allow "$MIGRATE_SA" "$DB_PASSWORD_SLOT"

echo "==> 4/6 Database login backup_app"
DB_URL="$(read_slot staging-db-url)"
DB_USER="$(read_slot staging-db-user)"
HOST_PORT_DB="$(printf '%s' "$DB_URL" | sed -E 's|^jdbc:postgresql://([^?]+).*|\1|')"
if [[ ! "$HOST_PORT_DB" =~ ^([^:/]+):([0-9]+)/([^/]+)$ ]]; then
    echo "ERROR: staging-db-url is not a jdbc:postgresql://host:port/db URL" >&2
    exit 2
fi
DB_HOST="${BASH_REMATCH[1]}" DB_PORT="${BASH_REMATCH[2]}" DB_NAME="${BASH_REMATCH[3]}"
SQL="$(cat dev/backup/backup-role.sql)"
[[ "$DB_HOST$DB_USER$SQL" != *"~"* ]] || { echo "ERROR: '~' collides with the env-vars delimiter" >&2; exit 3; }
gc run jobs delete "$ROLE_JOB" --region="$REGION" >/dev/null 2>&1 || true
# shellcheck disable=SC2016  # expanded inside the job, not here
retry gc run jobs create "$ROLE_JOB" --region="$REGION" --image="$IMAGE" --service-account="$MIGRATE_SA" \
    --command=sh --args=-c \
    --args='PGOPTIONS="-c backup_app.password=$BACKUP_APP_PW" psql -X -v ON_ERROR_STOP=1 -v SHOW_CONTEXT=never -v VERBOSITY=terse -c "$SQL"' \
    --set-env-vars="^~^PGHOST=$DB_HOST~PGPORT=$DB_PORT~PGDATABASE=$DB_NAME~PGUSER=$DB_USER~PGSSLMODE=require~SQL=$SQL" \
    --set-secrets="PGPASSWORD=staging-db-password:latest,BACKUP_APP_PW=$DB_PASSWORD_SLOT:latest" \
    --max-retries=0 --task-timeout=120s
STATUS=0
gc run jobs execute "$ROLE_JOB" --region="$REGION" --wait >/dev/null 2>&1 || STATUS=$?
sleep 10
job_logs "$ROLE_JOB" | grep -E 'provisioned|ERROR|FATAL' || true
gc run jobs delete "$ROLE_JOB" --region="$REGION" >/dev/null 2>&1 || true
[[ $STATUS -eq 0 ]] || { echo "ERROR: the backup_app job failed (see the log lines above)" >&2; exit 4; }

echo "==> 5/6 Cloud Run Jobs"
ACCOUNT_ID="$(read_slot staging-r2-account-id)"
LOG_BUCKET="$(read_slot "$LOG_BUCKET_SLOT")"
R2_ENDPOINT="https://$ACCOUNT_ID.r2.cloudflarestorage.com"
retry gc run jobs deploy "$BACKUP_JOB" --region="$REGION" --image="$IMAGE" --service-account="$BACKUP_SA" \
    --command=/backup/backup.sh \
    --set-env-vars="BACKUP_ENV=$ENV_NAME,BACKUP_BUCKET=$BACKUP_BUCKET,AGE_RECIPIENT=$AGE_RECIPIENT,AWS_ENDPOINT_URL=$R2_ENDPOINT,PGHOST=$DB_HOST,PGPORT=$DB_PORT,PGDATABASE=$DB_NAME,PGUSER=backup_app,PGSSLMODE=require" \
    --set-secrets="PGPASSWORD=$DB_PASSWORD_SLOT:latest,AWS_ACCESS_KEY_ID=$R2_ID_SLOT:latest,AWS_SECRET_ACCESS_KEY=$R2_SECRET_SLOT:latest" \
    --memory=512Mi --cpu=1 --max-retries=1 --task-timeout=1800s
echo "    $BACKUP_JOB"
retry gc run jobs deploy "$VERIFY_JOB" --region="$REGION" --image="$IMAGE" --service-account="$RESTORE_SA" \
    --command=/backup/restore-reconcile.sh \
    --set-env-vars="BACKUP_BUCKET=$BACKUP_BUCKET,DELETION_LOG_BUCKET=$LOG_BUCKET,AWS_ENDPOINT_URL=$R2_ENDPOINT" \
    --set-secrets="AGE_IDENTITY=$AGE_SLOT:latest,AWS_ACCESS_KEY_ID=$R2_READ_ID_SLOT:latest,AWS_SECRET_ACCESS_KEY=$R2_READ_SECRET_SLOT:latest" \
    --memory=2Gi --cpu=1 --max-retries=0 --task-timeout=1800s
echo "    $VERIFY_JOB"

echo "==> 6/6 Cloud Scheduler"
schedule() { # job, cron (WIB)
    local verb=create
    gc scheduler jobs describe "$1" --location="$REGION" >/dev/null 2>&1 && verb=update
    gc run jobs add-iam-policy-binding "$1" --region="$REGION" \
        --member="serviceAccount:$INVOKER_SA" --role=roles/run.invoker >/dev/null
    gc scheduler jobs "$verb" http "$1" --location="$REGION" --schedule="$2" --time-zone=Asia/Jakarta \
        --uri="https://run.googleapis.com/v2/projects/$PROJECT/locations/$REGION/jobs/$1:run" \
        --http-method=POST --oauth-service-account-email="$INVOKER_SA" >/dev/null
    echo "    $1: $2 WIB ($verb)"
}
if $SCHEDULE; then
    schedule "$BACKUP_JOB" "0 2 * * 0"
    schedule "$VERIFY_JOB" "0 3 1 * *"
else
    echo "    skipped (--no-schedule)"
fi

echo
echo "Done."
if $NEW_AGE_KEY; then age_key_reminder; fi
echo "Next, the drill: dev/scripts/provision-backup-staging.sh --drill"
