#!/usr/bin/env bash
# Offline test of provision-api-sa-staging.sh (#710): every mode runs against a stub `gcloud`, so
# nothing reaches GCP. Each case starts from a clean end state in its own directory.
# Run by MainDataSourceConfigTest; by hand: dev/scripts/test-provision-api-sa-staging.sh

set -uo pipefail

SCRIPT="$(cd "$(dirname "$0")" && pwd)/provision-api-sa-staging.sh"
ROOT="$(mktemp -d)"
trap 'rm -rf "$ROOT"' EXIT
mkdir "$ROOT/bin"

cat >"$ROOT/bin/gcloud" <<'STUB_GCLOUD'
#!/usr/bin/env bash
m="$(sed -nE 's/.*--member=([^ ]+).*/\1/p' <<<"$*")"
[[ -f "$STUB/deny" && "$*" == "$(cat "$STUB/deny")"* ]] && exit 1
# Any other role than secretAccessor changes nothing, so the reader counts below catch it.
[[ "$*" == *-iam-policy-binding* && "$*" != *"--role=roles/secretmanager.secretAccessor "* ]] && exit 0
case "$*" in
    "secrets list"*) ls "$STUB/slots" ;;
    "secrets get-iam-policy"*) cat "$STUB/slots/$3" ;;
    "secrets add-iam-policy-binding"*) grep -qxF "$m" "$STUB/slots/$3" || echo "$m" >>"$STUB/slots/$3" ;;
    "secrets remove-iam-policy-binding"*)
        echo "$3" >>"$STUB/removed"
        left="$(grep -vxF "$m" "$STUB/slots/$3")"
        printf '%s\n' "$left" >"$STUB/slots/$3"
        ;;
    "iam service-accounts describe"*) [[ -f "$STUB/created" ]] ;;
    "iam service-accounts create"*) touch "$STUB/created" ;;
    "iam service-accounts list"*) echo migrate@stub ;;
    # The real command prints one blank row for an empty policy.
    "iam service-accounts get-iam-policy"*) cat "$STUB/on-migrate" 2>/dev/null || printf '\t\n' ;;
    "projects get-iam-policy"*) cat "$STUB/project" ;;
    "run services describe"*) cut -d' ' -f1 "$STUB/revisions" ;;
    "run revisions describe"*) awk -v r="$4" '$1 == r { print $2 }' "$STUB/revisions" ;;
    *) echo "unexpected gcloud call: $*" >&2; exit 9 ;;
esac
STUB_GCLOUD
chmod +x "$ROOT/bin/gcloud"

sa() { echo "serviceAccount:$1@nearyou-staging.iam.gserviceaccount.com"; }
API="$(sa nearyou-api-staging)"
MIGRATE="$(sa nearyou-migrate-staging)"
FIREBASE="$(sa firebase-adminsdk-fbsvc)"
COMPUTE="serviceAccount:$(sed -n 's/^COMPUTE_SA="\(.*\)"$/\1/p' "$SCRIPT")"
SLOTS="$(bash "$SCRIPT" slots)"
BOUND="$(wc -l <<<"$SLOTS" | tr -d ' ')"

start() {
    export STUB="$ROOT/$1"
    mkdir -p "$STUB/slots"
    for s in $SLOTS; do echo "$API" >"$STUB/slots/$s"; done
    echo "$MIGRATE" >"$STUB/slots/staging-db-password"
    echo "$MIGRATE" >"$STUB/slots/staging-db-url"
    printf '%s\t%s\n' roles/editor "$COMPUTE" roles/firebaseauth.admin "$FIREBASE" \
        roles/cloudconfig.admin "$FIREBASE" roles/firebase.sdkAdminServiceAgent "$FIREBASE" \
        roles/owner user:operator@example.com >"$STUB/project"
    echo "new ${API#*:}" >"$STUB/revisions"
    touch "$STUB/created"
}
run() { PATH="$ROOT/bin:$PATH" bash "$SCRIPT" "$@" 2>&1; }
readable_by() { grep -lxF "$1" "$STUB"/slots/* | wc -l | tr -d ' '; }
expect() { # expect <case> <actual> <expected>
    [[ "$2" == "$3" ]] && echo "ok   $1" || echo "FAIL $1: got '$2', expected '$3'"
}
# check must exit 1 and report exactly the lines that match <pattern>
flags() {
    local out rc
    out="$(run check)"
    rc=$?
    expect "$1: exit" "$rc" 1
    expect "$1: named" "$(grep 'NOT YET' <<<"$out" | grep -cE "$2")/$(grep -c 'NOT YET' <<<"$out")" "$3/$3"
}

{
    ( start end; run check >/dev/null; expect "end state: exit" $? 0 ) &
    ( start public; echo allAuthenticatedUsers >>"$STUB/slots/staging-db-password"
        flags "public reader of the owner password" 'allAuthenticatedUsers' 2 ) &
    ( start fbslot; echo "$FIREBASE" >>"$STUB/slots/staging-db-password"
        flags "Firebase SA reads the owner password" 'staging-db-password: .*firebase' 1 ) &
    ( start fbrole; printf 'roles/iam.serviceAccountTokenCreator\t%s\n' "$FIREBASE" >>"$STUB/project"
        flags "Firebase SA mints tokens" 'Firebase.*TokenCreator' 1 ) &
    ( start fbother; printf '%s\t%s\n' projects/p/roles/custom "$FIREBASE" roles/iam.serviceAccountUser "$FIREBASE" \
            >>"$STUB/project"
        flags "Firebase SA has other roles" 'Firebase.*custom.*serviceAccountUser' 1 ) &
    ( start comp; printf 'roles/secretmanager.secretAccessor\t%s\n' "$COMPUTE" >>"$STUB/project"
        flags "compute SA reads every slot" 'compute.*secretAccessor|staging-db-password: .*compute' 2 ) &
    ( start serving; echo "old ${COMPUTE#*:}" >>"$STUB/revisions"; echo "$COMPUTE" >>"$STUB/slots/staging-redis-url"
        flags "compute SA serves and reads" 'as the API SA: .*-compute@|reads no slot: staging-redis-url' 2 ) &
    ( start other; printf 'roles/secretmanager.%s\tserviceAccount:%s@stub\n' secretAccessor reader admin boss \
            >>"$STUB/project"
        flags "other SAs read every slot" 'staging-db-password: .*reader@stub.*boss@stub' 1 ) &
    ( start group; printf 'roles/viewer\t%s\n' group:team@example.com domain:example.com >>"$STUB/project"
        flags "group and domain on the project" 'group:team.*domain:example' 1 ) &
    ( start onsa; printf 'roles/iam.serviceAccountTokenCreator\t%s\n' "$API" >"$STUB/on-migrate"
        flags "binding on the migrate SA" 'migrate@stub roles/iam.serviceAccountTokenCreator' 1 ) &
    ( start api; printf 'roles/viewer\t%s\n' "$API" >>"$STUB/project"
        echo "$API" >>"$STUB/slots/staging-db-url"; : >"$STUB/slots/staging-redis-url"
        flags "API SA: role, extra slot, missing slot" 'roles/viewer|other slot: staging-db-url|binds: staging-redis-url' 3 ) &
    n=0
    for call in "secrets get-iam-policy staging-db-password" "iam service-accounts get-iam-policy" \
        "projects get-iam-policy" "run services describe" "run revisions describe"; do
        n=$((n + 1))
        # Not a fixed status: xargs exits 1 on macOS and 123 on Linux.
        ( start "deny$n"; echo "$call" >"$STUB/deny"
            expect "check when '$call' fails" "$(run check >/dev/null && echo passed || echo stopped)" stopped ) &
    done
    ( start early; echo "$COMPUTE" >>"$STUB/slots/staging-redis-url"; echo "old ${COMPUTE#*:}" >>"$STUB/revisions"
        run revoke-compute >/dev/null; expect "revoke with an old revision: exit" $? 3
        expect "revoke with an old revision: changes" "$(cat "$STUB/removed" 2>/dev/null)" "" ) &
    ( start revoke; for f in "$STUB"/slots/*; do echo "$COMPUTE" >>"$f"; done
        run revoke-compute >/dev/null; expect "revoke: exit" $? 0
        expect "revoke: compute SA slots" "$(readable_by "$COMPUTE")" 0
        expect "revoke: API SA slots" "$(readable_by "$API")" "$BOUND"
        run restore-compute >/dev/null; expect "restore: compute SA slots" "$(readable_by "$COMPUTE")" "$BOUND" ) &
    ( start grant; for f in "$STUB"/slots/*; do : >"$f"; done; rm "$STUB/created"
        run grant >/dev/null; run grant >/dev/null; expect "grant twice: exit" $? 0
        expect "grant twice: SA created" "$(ls "$STUB/created")" "$STUB/created"
        expect "grant twice: API SA slots" "$(readable_by "$API")" "$BOUND"
        expect "grant twice: owner password readers" "$(cat "$STUB/slots/staging-db-password")" "" ) &
    wait
} >"$ROOT/results"

cat "$ROOT/results"
# A case that dies early prints less, so the number of passes is part of the test.
[[ "$(grep -c '^ok ' "$ROOT/results")" == 36 ]] && ! grep -q '^FAIL' "$ROOT/results"
