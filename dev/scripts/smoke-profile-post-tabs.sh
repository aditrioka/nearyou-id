#!/usr/bin/env bash
# Smoke test for `profile-post-tabs` — verifies the profile post lists and the profile header fields on a real
# deploy. Read-only: it changes no state.
#   1. Both list routes with NO Authorization → HTTP 401. Needs no secret.
#   2. Authed GET /api/v1/users/{self}/posts → 200 with a `posts` array and no `latitude` / `longitude` / `upsell`.
#   3. Authed GET /api/v1/user/liked-posts → 200 with a `posts` array and no `upsell`.
#   4. Authed GET /api/v1/users/{self} → 200 carrying a numeric `postCount` and a `joinedAt`.
#   5. Authed GET /api/v1/users/{random uuid}/posts → 404 with the constant `user_not_found` body.
#   6. A malformed cursor → 400 `invalid_cursor`; a non-UUID user id → 400 `invalid_request`.
#
# Pre-archive smoke per `openspec/project.md` § Staging deploy timing. No secret slot, no migration and no new
# DB connection: this confirms the routes are wired and the list + header queries execute against the real schema.
#
# Usage:
#   dev/scripts/smoke-profile-post-tabs.sh [--api-base <url>] --unauth-only
#   dev/scripts/smoke-profile-post-tabs.sh [--api-base <url>] <user-uuid>
#
# Defaults to https://api-staging.nearyou.id. The authed steps mint a JWT via `dev/scripts/mint-dev-jwt.sh`; for
# staging that needs the RSA key (operator-held):
#   KTOR_RSA_PRIVATE_KEY="$(gcloud secrets versions access latest \
#     --secret=staging-ktor-rsa-private-key --project=nearyou-staging)" \
#   dev/scripts/smoke-profile-post-tabs.sh <user-uuid>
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
FAIL=0
PROBE_ID="00000000-0000-4000-8000-000000000000"

pass() { echo "    PASS ✓"; }
fail() {
    echo "    FAIL: $1" >&2
    FAIL=1
}

# $1 url, $2 optional bearer → prints "<code>\n<body>"
fetch() {
    if [[ -n "${2:-}" ]]; then
        curl -sS -H "Authorization: Bearer $2" -w $'\n%{http_code}' "$1"
    else
        curl -sS -w $'\n%{http_code}' "$1"
    fi
}
code_of() { echo "$1" | tail -1; }
body_of() { echo "$1" | sed '$d'; }

echo "==> Smoke profile-post-tabs"
echo "    API base: $API_BASE"
echo

echo "==> 1. Both list routes with NO Authorization → expect 401"
for path in "/api/v1/users/$PROBE_ID/posts" "/api/v1/user/liked-posts"; do
    CODE="$(code_of "$(fetch "$API_BASE$path")")"
    echo "    $path → HTTP $CODE"
    if [[ "$CODE" == "401" ]]; then pass; else fail "expected 401, got $CODE"; fi
done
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

check_list() { # $1 label, $2 url
    local resp code body
    resp="$(fetch "$2" "$JWT")"
    code="$(code_of "$resp")"
    body="$(body_of "$resp")"
    echo "    HTTP $code · $(echo "$body" | jq -r 'if (.posts | type) == "array" then "\(.posts | length) posts" else "no posts array" end' 2>/dev/null || echo 'unparseable')"
    if [[ "$code" != "200" ]]; then
        fail "$1: expected 200, got $code"
    elif ! echo "$body" | jq -e '(.posts | type) == "array" and (has("upsell") | not)
            and ([.posts[] | has("latitude") or has("longitude")] | any | not)' > /dev/null; then
        fail "$1: expected a posts array with no upsell and no coordinates"
    else
        pass
    fi
}

echo "==> 2. Authed GET /api/v1/users/{self}/posts → expect 200, no coordinates, no upsell"
check_list "own posts" "$API_BASE/api/v1/users/$USER_UUID/posts"
echo

echo "==> 3. Authed GET /api/v1/user/liked-posts → expect 200, no upsell"
check_list "liked posts" "$API_BASE/api/v1/user/liked-posts"
echo

echo "==> 4. Authed GET /api/v1/users/{self} → expect postCount (number) + joinedAt"
RESP="$(fetch "$API_BASE/api/v1/users/$USER_UUID" "$JWT")"
BODY="$(body_of "$RESP")"
echo "    HTTP $(code_of "$RESP") · postCount=$(echo "$BODY" | jq -r '.postCount // "absent"') joinedAt=$(echo "$BODY" | jq -r '.joinedAt // "absent"')"
if [[ "$(code_of "$RESP")" == "200" ]] && echo "$BODY" | jq -e '(.postCount | type) == "number" and (.joinedAt | type) == "string"' > /dev/null; then
    pass
else
    fail "expected 200 with a numeric postCount and a joinedAt string"
fi
echo

echo "==> 5. Authed GET /api/v1/users/{unknown}/posts → expect the constant 404 body"
RESP="$(fetch "$API_BASE/api/v1/users/$PROBE_ID/posts" "$JWT")"
echo "    HTTP $(code_of "$RESP") · $(body_of "$RESP")"
if [[ "$(code_of "$RESP")" == "404" && "$(body_of "$RESP")" == '{"error":{"code":"user_not_found"}}' ]]; then
    pass
else
    fail "expected 404 {\"error\":{\"code\":\"user_not_found\"}}"
fi
echo

echo "==> 6. Malformed cursor → 400 invalid_cursor; non-UUID id → 400 invalid_request"
RESP="$(fetch "$API_BASE/api/v1/user/liked-posts?cursor=not-a-cursor" "$JWT")"
echo "    cursor: HTTP $(code_of "$RESP") · $(body_of "$RESP" | jq -r '.error.code // empty' 2>/dev/null)"
if [[ "$(code_of "$RESP")" == "400" && "$(body_of "$RESP" | jq -r '.error.code' 2>/dev/null)" == "invalid_cursor" ]]; then
    pass
else
    fail "expected 400 invalid_cursor"
fi
RESP="$(fetch "$API_BASE/api/v1/users/not-a-uuid/posts" "$JWT")"
echo "    id: HTTP $(code_of "$RESP") · $(body_of "$RESP" | jq -r '.error.code // empty' 2>/dev/null)"
if [[ "$(code_of "$RESP")" == "400" && "$(body_of "$RESP" | jq -r '.error.code' 2>/dev/null)" == "invalid_request" ]]; then
    pass
else
    fail "expected 400 invalid_request"
fi
echo

if [[ "$FAIL" -eq 0 ]]; then
    echo "==> SMOKE PASSED ✓"
    exit 0
fi
echo "==> SMOKE FAILED ✗" >&2
exit 1
