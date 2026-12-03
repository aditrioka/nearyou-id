#!/usr/bin/env bash
# Smoke test for `mobile-follow-list-inline-follow` (issue #307) — verifies the deployed
# `GET /api/v1/users/{id}/followers` + `/following` rows carry the viewer-relative
# `followedByViewer` + `isSelf` booleans (follow-system).
#
# Read-only and idempotent: no follow edge is written. Run it against a branch deploy
# (`gh workflow run deploy-staging.yml --ref mobile-follow-list-inline-follow`) or, after the
# squash-merge, against the main auto-deploy.
#
# What it asserts:
#  - both lists answer 200 for the user's own profile;
#  - every row has `followedByViewer` and `isSelf` as JSON booleans (and no snake_case variant);
#  - every row of the user's OWN following list has `followedByViewer = true`, `isSelf = false`;
#  - the user's own row never appears with `followedByViewer = true`.
# Block exclusion, the constant 404 and third-party viewer state are covered by
# FollowEndpointsTest (no deploy-config surface).
#
# Usage:
#   KTOR_RSA_PRIVATE_KEY="$(gcloud secrets versions access latest \
#     --secret=staging-ktor-rsa-private-key --project=nearyou-staging)" \
#     dev/scripts/smoke-mobile-follow-list-inline-follow.sh [--api-base <url>] <user-uuid>
#
# The user should follow at least one visible user so the following-list assertion has rows
# (an empty list passes trivially and is reported as such).
#
# Exit codes: 0 pass · 1 assertion failed · 2 usage / mint error.
set -euo pipefail

API_BASE="https://api-staging.nearyou.id"
while [[ "$#" -gt 0 ]]; do
    case "$1" in
        --api-base) API_BASE="$2"; shift 2 ;;
        --help|-h) sed -n '2,/^$/p' "$0" | sed 's/^# \?//'; exit 0 ;;
        --*) echo "Unknown flag: $1" >&2; exit 2 ;;
        *) USER_UUID="$1"; shift ;;
    esac
done
if [[ -z "${USER_UUID:-}" ]]; then
    echo "usage: $0 [--api-base <url>] <user-uuid>" >&2
    exit 2
fi

repo_root="$(cd "$(dirname "$0")/../.." && pwd)"
JWT="$("$repo_root/dev/scripts/mint-dev-jwt.sh" "$USER_UUID")"
if [[ -z "$JWT" ]]; then
    echo "ERROR: JWT mint failed — check KTOR_RSA_PRIVATE_KEY." >&2
    exit 2
fi

body="$(mktemp)"
trap 'rm -f "$body"' EXIT
fail=0

for side in followers following; do
    status="$(curl -sS -o "$body" -w '%{http_code}' -H "Authorization: Bearer $JWT" \
        "$API_BASE/api/v1/users/$USER_UUID/$side")"
    rows="$(jq '.users | length' "$body" 2>/dev/null || echo "?")"
    echo "==> GET /$side → $status ($rows rows)"
    if [[ "$status" != "200" ]]; then
        echo "FAIL: expected 200"; fail=1; continue
    fi
    if ! jq -e '.users | all(has("followedByViewer") and has("isSelf")
            and (.followedByViewer | type == "boolean") and (.isSelf | type == "boolean")
            and (has("followed_by_viewer") | not) and (has("is_self") | not))' "$body" >/dev/null; then
        echo "FAIL: a row is missing followedByViewer/isSelf booleans (or carries a snake_case key)"; fail=1
    fi
    if ! jq -e '.users | all((.isSelf and .followedByViewer) | not)' "$body" >/dev/null; then
        echo "FAIL: a self row reports followedByViewer = true"; fail=1
    fi
    if [[ "$side" == "following" ]]; then
        if ! jq -e '.users | all(.followedByViewer and (.isSelf | not))' "$body" >/dev/null; then
            echo "FAIL: own following list has a row that is not followedByViewer (or is isSelf)"; fail=1
        fi
        [[ "$rows" == "0" ]] && echo "NOTE: following list is empty — the all-followed assertion passed trivially"
    fi
done

if [[ "$fail" -ne 0 ]]; then
    echo "==> SMOKE FAILED"; exit 1
fi
echo "==> SMOKE PASSED"
