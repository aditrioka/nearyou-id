#!/usr/bin/env bash
# Runtime service account of the staging API, `nearyou-api-staging` (#710, database-role-separation).
#
# The service used to run as the default compute SA, which holds project `roles/editor`: code in
# the serving container could start a job as the migrate SA and reach the owner password. The API
# calls no Google API with ambient credentials (FCM, Remote Config and Vision use key JSON from
# their own slots), so its SA needs secretAccessor on the slots the deploy binds, and nothing else:
# no project role. Cloud Run ships stdout logs and pulls the image with its own service agent.
#
# USAGE: dev/scripts/provision-api-sa-staging.sh <mode>
#   slots            print the slots the service binds, read from deploy-staging.yml (no gcloud)
#   grant            create the SA when absent; secretAccessor on each of those slots. Idempotent:
#                    re-run it after adding a slot to the deploy, before that deploy runs
#   check            read-only: exit 0 only in the end state (each line says what is missing)
#   revoke-compute   remove the compute SA's secretAccessor from every slot. Refuses while any
#                    revision that has traffic or a tag still runs as another SA
#   restore-compute  give the compute SA the service's slots back (first step of a rollback)
#
# Order, rollback and the Firebase step: docs/07-Operations.md § Runtime service account of the API.
#
# WHO can run it: Owner, or secretmanager.admin + iam.serviceAccountAdmin + run.viewer +
# iam.securityReviewer on nearyou-staging. It never reads a secret value.
#
# ponytail: staging only. Production gets its own SA with deploy-production.yml (Bucket 2, #554).

set -euo pipefail

PROJECT="nearyou-staging"
REGION="asia-southeast1"
SERVICE="nearyou-backend-staging"
API_SA="nearyou-api-staging@${PROJECT}.iam.gserviceaccount.com"
COMPUTE_SA="27815942904-compute@developer.gserviceaccount.com"
MIGRATE_SA="nearyou-migrate-staging@${PROJECT}.iam.gserviceaccount.com"
# The service holds this account's key (staging-firebase-admin-sa).
FIREBASE_SA="firebase-adminsdk-fbsvc@${PROJECT}.iam.gserviceaccount.com"
WORKFLOW="$(cd "$(dirname "$0")/../.." && pwd)/.github/workflows/deploy-staging.yml"

# The deploy workflow is the only list of what the service binds.
slots() {
    sed -n '/gcloud run deploy "\${SERVICE}"/,$p' "$WORKFLOW" |
        grep -oE '=staging-[a-z0-9-]+:latest' | sed -e 's/^=//' -e 's/:latest$//' | sort -u
}

# "<slot> <member>" for every binding on every slot of the project.
readers() {
    gcloud secrets list --project="$PROJECT" --format='value(name.basename())' |
        xargs -P 8 -I{} bash -c '
            members="$(gcloud secrets get-iam-policy "$1" --project="$2" \
                --flatten="bindings[].members[]" --format="value(bindings.members)")" || exit 1
            for m in $members; do printf "%s %s\n" "$1" "$m"; done' _ {} "$PROJECT"
}

slots_read_by() { awk -v m="serviceAccount:$1" '$2 == m { print $1 }' | sort -u; }

# "<role> <member>" for every binding on the project.
project_bindings() {
    gcloud projects get-iam-policy "$PROJECT" --flatten='bindings[].members[]' \
        --format='value(bindings.role,bindings.members)'
}

roles_of() { awk -v m="serviceAccount:$1" '$2 == m { print $1 }' | sort -u; }

# "<service account> <role> <member>" for every binding on a service account itself.
sa_bindings() {
    gcloud iam service-accounts list --project="$PROJECT" --format='value(email)' |
        xargs -P 8 -I{} bash -c '
            out="$(gcloud iam service-accounts get-iam-policy "$1" --project="$2" \
                --flatten="bindings[].members[]" --format="value(bindings.role,bindings.members)")" || exit 1
            # An empty policy prints one blank row.
            printf "%s\n" "$out" | awk -v sa="$1" "NF { print sa, \$1, \$2 }"' _ {} "$PROJECT"
}

# SAs of the revisions that have traffic or a tag.
serving_sas() {
    local rev revs
    revs="$(gcloud run services describe "$SERVICE" --project="$PROJECT" --region="$REGION" \
        --flatten='status.traffic[]' --format='value(status.traffic.revisionName)')"
    [[ -n "$revs" ]] || { echo "ERROR: no serving revision found" >&2; return 1; }
    for rev in $revs; do
        gcloud run revisions describe "$rev" --project="$PROJECT" --region="$REGION" \
            --format='value(spec.serviceAccountName)' || return 1
    done | sort -u
}

# change_access <add|remove> <sa>: secretAccessor on each slot named on stdin.
change_access() {
    xargs -P 8 -I{} gcloud secrets "$1-iam-policy-binding" {} --project="$PROJECT" \
        --member="serviceAccount:$2" --role=roles/secretmanager.secretAccessor --quiet >/dev/null
}

grant() {
    if ! gcloud iam service-accounts describe "$API_SA" --project="$PROJECT" >/dev/null 2>&1; then
        echo "==> Creating $API_SA"
        gcloud iam service-accounts create "${API_SA%%@*}" --project="$PROJECT" \
            --display-name="Runtime of the staging API (#710)" --quiet >/dev/null
    fi
    # A new SA takes up to a minute to be accepted as a member, so retry; adding is idempotent.
    local attempt
    for attempt in 1 2 3 4; do
        echo "==> secretAccessor on $(slots | wc -l | tr -d ' ') slots for $API_SA (attempt $attempt)"
        if slots | change_access add "$API_SA"; then
            echo "==> DONE. Wait two minutes before a deploy: new bindings take time to apply."
            return 0
        fi
        sleep 20
    done
    echo "ERROR: could not grant every slot" >&2
    return 1
}

FAILED=0
report() { # report <label> <problem, empty when fine>
    if [[ -z "$2" ]]; then
        echo "ok       $1"
    else
        echo "NOT YET  $1: $(printf '%s' "$2" | tr '\n' ' ')"
        FAILED=1
    fi
}

# Allowlists for what the container can reach: the API, compute and Firebase SAs' roles, the owner
# password's readers, group or public members, and bindings on a service account.
check() {
    local all project sas on_sas
    all="$(readers)"
    project="$(project_bindings)"
    sas="$(serving_sas)"
    on_sas="$(sa_bindings)"
    report "the API SA holds no project role" "$(roles_of "$API_SA" <<<"$project")"
    report "the API SA reads every slot the service binds" \
        "$(comm -23 <(slots) <(slots_read_by "$API_SA" <<<"$all"))"
    report "the API SA reads no other slot" \
        "$(comm -13 <(slots) <(slots_read_by "$API_SA" <<<"$all"))"
    report "the service runs as the API SA" "$(grep -vxF "$API_SA" <<<"$sas" || true)"
    report "the compute SA reads no slot" "$(slots_read_by "$COMPUTE_SA" <<<"$all")"
    report "the compute SA holds no project role but editor" \
        "$(roles_of "$COMPUTE_SA" <<<"$project" | grep -vxF roles/editor || true)"
    report "the Firebase SA holds only its Firebase roles" \
        "$(roles_of "$FIREBASE_SA" <<<"$project" |
            grep -vxE 'roles/(firebase\.sdkAdminServiceAgent|firebaseauth\.admin|cloudconfig\.admin)' || true)"
    report "only the migrate SA reads staging-db-password" \
        "$(awk -v m="serviceAccount:$MIGRATE_SA" '$1 == "staging-db-password" && $2 != m { print $2 }' <<<"$all"
            awk '$1 ~ /^roles\/secretmanager\.(admin|secretAccessor)$/ { print $2, "(project)" }' <<<"$project")"
    report "no group, domain or public member on the project or a slot" \
        "$(awk '$2 !~ /^(user|serviceAccount|deleted):/ { print $1, $2 }' <<<"$project"$'\n'"$all" | grep . || true)"
    report "no service account is open to another member" "$on_sas"
    return "$FAILED"
}

revoke_compute() {
    local sas targets
    sas="$(serving_sas)"
    if [[ "$sas" != "$API_SA" ]]; then
        echo "ERROR: a revision with traffic or a tag runs as: $(tr '\n' ' ' <<<"$sas")" >&2
        echo "It would fail to start new instances. Deploy with $API_SA first; if you did," >&2
        echo "release pinned traffic (update-traffic --to-latest) and remove old tags." >&2
        exit 3
    fi
    targets="$(readers | slots_read_by "$COMPUTE_SA")"
    if [[ -z "$targets" ]]; then
        echo "==> The compute SA reads no slot: nothing to do"
        return 0
    fi
    echo "==> Removing secretAccessor for $COMPUTE_SA from:"
    printf '%s\n' "$targets"
    printf '%s\n' "$targets" | change_access remove "$COMPUTE_SA"
}

if ! slots | grep -qx 'staging-main-app-db-connection-string'; then
    echo "ERROR: could not read the service's slots from $WORKFLOW" >&2
    exit 2
fi

case "${1:-}" in
    slots) slots ;;
    grant) grant ;;
    check) check ;;
    revoke-compute) revoke_compute ;;
    restore-compute)
        echo "==> secretAccessor on the service's slots for $COMPUTE_SA"
        slots | change_access add "$COMPUTE_SA"
        ;;
    *)
        sed -n '2,/^$/p' "$0" | sed -E 's/^# ?//'
        exit 64
        ;;
esac
