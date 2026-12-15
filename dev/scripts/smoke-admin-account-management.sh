#!/usr/bin/env bash
# Read-only smoke for admin-account-management against a staging deploy.
#
# Exercises the owner-only admin-accounts page and the enrollment route through
# the real Cloudflare → Google Frontend → Cloud Run chain. Writes nothing beyond
# the login's own audit row and the logout:
#   [a] unauthenticated GET /admin/admin-accounts → 302 /admin/login
#   [b] owner login (303) → __Host-admin_session cookie
#   [c] GET /admin/admin-accounts → 200, no-store, the "Add admin" form (staging
#       allows create), the quota chip and the owner's own row
#   [d] HX-Request → the table fragment alone
#   [e] GET /admin/enroll/<unknown token> → 404, no-store, no-referrer, generic text
#   [f] logout
# The non-owner 403 is not covered here (the smoke admin is an owner); it is
# pinned by AdminAccountsRouteTest and the local E2E.
#
# Credentials: the staging smoke admin (an owner) from the macOS Keychain,
# service `nearyou-staging-smoke-admin`, accounts email / password / totp. They
# are read inside this script and handed to curl through a stdin config, never
# argv, env or disk. STAGING_TEST_EMAIL / _PASSWORD / _TOTP_SECRET override.
#
# Usage: dev/scripts/smoke-admin-account-management.sh [--api-base https://api-staging.nearyou.id]
set -euo pipefail

API_BASE="https://api-staging.nearyou.id"
if [ "${1:-}" = "--api-base" ]; then API_BASE="$2"; shift 2; fi

command -v oathtool >/dev/null 2>&1 || { echo "oathtool not installed (brew install oath-toolkit)"; exit 1; }

keychain() { security find-generic-password -s nearyou-staging-smoke-admin -a "$1" -w; }
email="${STAGING_TEST_EMAIL:-$(keychain email)}"
password="${STAGING_TEST_PASSWORD:-$(keychain password)}"
totp_secret="${STAGING_TEST_TOTP_SECRET:-$(keychain totp)}"

pass() { echo "  ✓ $1"; }
fail() { echo "  ✗ $1" >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# A curl config line value: backslash and double quote escaped.
cfg() { printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'; }

PAGE="/admin/admin-accounts"

echo "[a] unauthenticated GET $PAGE → 302 /admin/login"
anon="$(curl -sS -i "$API_BASE$PAGE")"
echo "$anon" | head -1 | grep -q " 302" || fail "expected 302 on an unauthenticated GET"
echo "$anon" | grep -qi "^location: /admin/login" || fail "missing Location: /admin/login"
pass "auth gate redirects to /admin/login"

echo "[b] owner login (303) → session cookie"
code="$(oathtool --totp -b "$totp_secret")"
login="$(printf 'data-urlencode = "email=%s"\ndata-urlencode = "password=%s"\ndata-urlencode = "totp=%s"\n' \
    "$(cfg "$email")" "$(cfg "$password")" "$code" |
    curl -sS -i -K - -c "$tmp/cookies.txt" "$API_BASE/admin/login")"
echo "$login" | head -1 | grep -q " 303" || fail "expected 303 from the login POST"
grep -q "__Host-admin_session" "$tmp/cookies.txt" || fail "no __Host-admin_session cookie"
pass "logged in"

echo "[c] GET $PAGE → 200 owner page"
page="$(curl -sS -i -b "$tmp/cookies.txt" "$API_BASE$PAGE")"
echo "$page" | head -1 | grep -q " 200" || fail "expected 200 for the owner"
echo "$page" | grep -qi "^cache-control: no-store" || fail "missing Cache-Control: no-store"
echo "$page" | grep -q "Admin accounts" || fail "page heading missing"
echo "$page" | grep -q "Create + issue link" || fail "the Add admin form is missing (staging allows create)"
echo "$page" | grep -q "Account quota" || fail "quota chip missing"
echo "$page" | grep -qF "$email" || fail "the owner's own row is missing"
pass "owner page renders with the create form, quota chip and own row"

echo "[d] HX-Request → fragment only"
frag="$(curl -sS -H "HX-Request: true" -b "$tmp/cookies.txt" "$API_BASE$PAGE")"
echo "$frag" | grep -q 'id="admin-accounts-table"' || fail "fragment missing the table container"
echo "$frag" | grep -q "<html" && fail "HX response carried the full layout"
pass "HTMX fragment"

echo "[e] unknown enrollment link → generic 404"
token="$(head -c 32 /dev/urandom | base64 | tr '+/' '-_' | tr -d '=' | head -c 43)"
enroll="$(curl -sS -i "$API_BASE/admin/enroll/$token")"
echo "$enroll" | head -1 | grep -q " 404" || fail "expected 404 for an unknown link"
echo "$enroll" | grep -qi "^cache-control: no-store" || fail "missing Cache-Control: no-store on the 404"
echo "$enroll" | grep -q 'content="no-referrer"' || fail "missing the no-referrer meta"
echo "$enroll" | grep -q "invalid or has expired" || fail "missing the generic invalid-link text"
pass "unknown link: 404, no-store, no-referrer"

echo "[f] logout"
csrf="$(curl -sS -b "$tmp/cookies.txt" "$API_BASE/admin/" | sed -n 's/.*name="csrf-token" content="\([^"]*\)".*/\1/p' | head -1)"
[ -n "$csrf" ] || fail "no csrf-token meta on /admin/"
out="$(curl -sS -o /dev/null -w "%{http_code}" -b "$tmp/cookies.txt" -H "X-CSRF-Token: $csrf" -X POST "$API_BASE/admin/logout")"
case "$out" in 2*|3*) pass "logged out ($out)" ;; *) fail "logout returned $out" ;; esac

echo "admin-account-management staging smoke: all checks passed"
