#!/usr/bin/env bash
# Encrypted logical backup: pg_dump | age -> R2 (#534, docs/04 § Backup Strategy).
#
# The dump is encrypted to a public key, so this job cannot read back what it wrote: the private key
# belongs to the restore side only. The encrypted file is completed locally before the upload. A
# pg_dump that dies halfway therefore uploads nothing, instead of a truncated object that looks fine.
#
# Env: PGHOST PGPORT PGDATABASE PGUSER PGPASSWORD (libpq; the role needs pg_read_all_data only),
#      AGE_RECIPIENT (age1…), BACKUP_ENV (staging|prod), BACKUP_BUCKET, BACKUP_STAMP (the drill only),
#      AWS_ENDPOINT_URL AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY.
set -Eeuo pipefail
umask 077

: "${PGHOST:?}" "${PGUSER:?}" "${PGDATABASE:?}" "${BACKUP_ENV:?}" "${BACKUP_BUCKET:?}" "${AWS_ENDPOINT_URL:?}"
[[ "${AGE_RECIPIENT:-}" == age1* ]] || { echo "AGE_RECIPIENT is not an age public key" >&2; exit 64; }

WORK="$(mktemp -d)"
finish() {
    local status=$?
    rm -rf "$WORK"
    [[ $status -eq 0 ]] || echo "event=db_backup status=failed exit=$status" >&2
}
trap finish EXIT

STAMP="${BACKUP_STAMP:-$(date -u +%Y%m%dT%H%M%SZ)}"
NAME="nearyou-$BACKUP_ENV-$STAMP.dump.age"

# App schemas only: `private` holds the realtime helper (V45); auth/storage/realtime/vault are
# Supabase's own and a new project brings them. With --schema, pg_dump skips extensions unless named.
# ponytail: /tmp is memory on Cloud Run, so the encrypted dump must fit the job's memory. Mount an
# ephemeral volume once dumps near 1 GB.
pg_dump --format=custom --compress=9 --lock-wait-timeout=60s --strict-names \
    --schema=public --schema=private \
    --extension=postgis --extension=pg_trgm --extension=btree_gist |
    age -r "$AGE_RECIPIENT" -o "$WORK/$NAME"
BYTES="$(wc -c <"$WORK/$NAME" | tr -d ' ')"

# Retention is by prefix (R2 lifecycle rules: weekly 84 d, monthly 365 d, yearly 5 y). Exactly one
# weekly run falls in the first seven days of a month.
TIERS=(weekly)
if ((10#${STAMP:6:2} <= 7)); then
    TIERS+=(monthly)
    [[ "${STAMP:4:2}" != "01" ]] || TIERS+=(yearly)
fi
for TIER in "${TIERS[@]}"; do
    aws s3 cp "$WORK/$NAME" "s3://$BACKUP_BUCKET/$TIER/$NAME" --no-progress --only-show-errors
    STORED="$(aws s3api head-object --bucket "$BACKUP_BUCKET" --key "$TIER/$NAME" --query ContentLength --output text)"
    [[ "$STORED" == "$BYTES" ]] || { echo "stored $STORED bytes, expected $BYTES" >&2; exit 65; }
    echo "event=db_backup status=ok key=$TIER/$NAME bytes=$BYTES seconds=$SECONDS"
done
