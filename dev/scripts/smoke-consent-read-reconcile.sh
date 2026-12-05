#!/usr/bin/env bash
# Smoke test for `consent-read-reconcile` — verifies `GET /api/v1/user/consent` on a
# real deploy:
#   1. GET with NO Authorization → HTTP 401 (auth gate enforced). Needs no secret.
#   2. Authed GET → HTTP 200 with the {analytics, crash, ads_personalization} triple
#      (all three booleans).
#   3. Authed PATCH {true,false,true} then GET → the GET returns exactly what the
#      PATCH stored (the read and the write share one wire shape).
#   4. The user's original triple is PATCHed back (the smoke leaves no state behind).
#
# Pre-archive smoke per `openspec/project.md` § Staging deploy timing. The change
# adds NO secret slot, NO migration and NO new DB connection, so the deploy-config
# risk is low: this confirms the route is wired and the own-row read executes.
#
# Usage:
#   dev/scripts/smoke-consent-read-reconcile.sh [--api-base <url>] --unauth-only
#   dev/scripts/smoke-consent-read-reconcile.sh [--api-base <url>] <user-uuid>
#
# Defaults to https://api-staging.nearyou.id. `--unauth-only` runs step 1 alone
# (no JWT). The authed steps mint a JWT via `dev/scripts/mint-dev-jwt.sh`; for
# staging that needs the RSA key (operator-held):
#   KTOR_RSA_PRIVATE_KEY="$(gcloud secrets versions access latest \
#     --secret=staging-ktor-rsa-private-key --project=nearyou-staging)" \
#   dev/scripts/smoke-consent-read-reconcile.sh <user-uuid>
#
# Exit codes: 0 passed · 1 an assertion failed · 2 usage / JWT mint error.

set -euo pipefail

API_BASE="https://api-staging.nearyou.id"
UNAUTH_ONLY=0

while [[ "$#" -gt 0 ]]; do
    case "$1" in
        --api-base)
            API_BASE="$2"
            shift 2
            ;;
        --unauth-only)
            UNAUTH_ONLY=1
            shift
            ;;
        --help|-h)
            sed -n '2,/^$/p' "$0" | sed 's/^# \?//'
            exit 0
            ;;
        --*)
            echo "Unknown flag: $1" >&2
            exit 2
            ;;
        *)
            USER_UUID="$1"
            shift
            ;;
    esac
done

if [[ "$UNAUTH_ONLY" -eq 0 && -z "${USER_UUID:-}" ]]; then
    echo "usage: $0 [--api-base <url>] (--unauth-only | <user-uuid>)" >&2
    exit 2
fi

repo_root="$(cd "$(dirname "$0")/../.." && pwd)"
URL="$API_BASE/api/v1/user/consent"
FAIL=0

echo "==> Smoke consent-read-reconcile (GET /api/v1/user/consent)"
echo "    API base: $API_BASE"
echo

echo "==> 1. GET with NO Authorization → expect 401"
CODE="$(curl -sS -o /dev/null -w '%{http_code}' "$URL")"
echo "    HTTP $CODE"
if [[ "$CODE" == "401" ]]; then
    echo "    PASS ✓"
else
    echo "    FAIL: expected 401, got $CODE" >&2
    FAIL=1
fi
echo

if [[ "$UNAUTH_ONLY" -eq 1 ]]; then
    [[ "$FAIL" -eq 0 ]] && { echo "==> SMOKE (unauth only) PASSED ✓"; exit 0; }
    echo "==> SMOKE FAILED ✗" >&2
    exit 1
fi

JWT="$("$repo_root/dev/scripts/mint-dev-jwt.sh" "$USER_UUID")"
if [[ -z "$JWT" ]]; then
    echo "ERROR: JWT mint failed — empty token returned. Check KTOR_RSA_PRIVATE_KEY." >&2
    exit 2
fi

get_triple() {
    local resp code body
    resp="$(curl -sS -H "Authorization: Bearer $JWT" -w $'\n%{http_code}' "$URL")"
    body="$(echo "$resp" | sed '$d')"
    code="$(echo "$resp" | tail -1)"
    [[ "$code" == "200" ]] || { echo "HTTP_$code"; return; }
    echo "$body" | jq -r '"\(.analytics) \(.crash) \(.ads_personalization)"'
}

patch_triple() { # $1 analytics $2 crash $3 ads → prints the HTTP code
    curl -sS -o /dev/null -w '%{http_code}' -X PATCH \
        -H "Authorization: Bearer $JWT" -H "Content-Type: application/json" \
        -d "{\"analytics\":$1,\"crash\":$2,\"ads_personalization\":$3}" "$URL"
}

echo "==> 2. Authed GET → expect 200 + three booleans"
ORIGINAL="$(get_triple)"
echo "    stored: $ORIGINAL"
if [[ "$ORIGINAL" =~ ^(true|false)\ (true|false)\ (true|false)$ ]]; then
    echo "    PASS ✓"
else
    echo "    FAIL: expected a 200 boolean triple, got '$ORIGINAL'" >&2
    echo "==> SMOKE FAILED ✗" >&2
    exit 1
fi
echo

echo "==> 3. PATCH {true,false,true} then GET → expect the GET to return it"
CODE="$(patch_triple true false true)"
AFTER="$(get_triple)"
echo "    PATCH HTTP $CODE · GET: $AFTER"
if [[ "$CODE" == "200" && "$AFTER" == "true false true" ]]; then
    echo "    PASS ✓"
else
    echo "    FAIL: expected PATCH 200 and GET 'true false true'" >&2
    FAIL=1
fi
echo

echo "==> 4. Restore the original triple ($ORIGINAL)"
read -r OA OC OD <<<"$ORIGINAL"
CODE="$(patch_triple "$OA" "$OC" "$OD")"
RESTORED="$(get_triple)"
echo "    PATCH HTTP $CODE · GET: $RESTORED"
if [[ "$CODE" == "200" && "$RESTORED" == "$ORIGINAL" ]]; then
    echo "    PASS ✓"
else
    echo "    FAIL: restore mismatch" >&2
    FAIL=1
fi
echo

if [[ "$FAIL" -eq 0 ]]; then
    echo "==> SMOKE PASSED ✓"
    exit 0
fi
echo "==> SMOKE FAILED ✗" >&2
exit 1
