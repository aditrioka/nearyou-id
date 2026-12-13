#!/usr/bin/env bash
# Smoke test for `admin-moderation-queue-viewer` (#624, #438) against a deployed
# backend (default: the staging branch deploy). Read-only apart from the login's
# own session + audit rows: it resolves nothing, so it needs no seeded queue row.
#
#   [a] GET /health/ready → 200
#   [b] unauthenticated GET /admin/moderation-queue → 302 /admin/login
#   [c] browser login (303) → __Host-admin_session cookie
#   [d] GET /admin/moderation-queue → 200, the page and its table render, and no
#       owned-elsewhere trigger (username_flagged / csam_detected) is listed
#   [e] HTMX GET with filters → 200 fragment (no layout), the filters reach SQL
#   [f] GET /admin/ → 200 with the Moderation queue quick-link card
#   [g] logout (cleanup)
#
# Usage (staging smoke admin, credentials read inline from the operator's Keychain):
#   K() { security find-generic-password -s nearyou-staging-smoke-admin -a "$1" -w; }
#   STAGING_TEST_EMAIL="$(K email)" STAGING_TEST_PASSWORD="$(K password)" \
#     STAGING_TEST_TOTP_SECRET="$(K totp)" dev/scripts/smoke-admin-moderation-queue-viewer.sh
#
# Each run spends one login against the #532 throttle (≤5 runs / 15 min per email).
set -euo pipefail

API_BASE="https://api-staging.nearyou.id"
if [ "${1:-}" = "--api-base" ]; then API_BASE="$2"; shift 2; fi

: "${STAGING_TEST_EMAIL:?set STAGING_TEST_EMAIL}"
: "${STAGING_TEST_PASSWORD:?set STAGING_TEST_PASSWORD}"
: "${STAGING_TEST_TOTP_SECRET:?set STAGING_TEST_TOTP_SECRET}"

command -v oathtool >/dev/null 2>&1 || { echo "oathtool not installed (brew install oath-toolkit)"; exit 1; }

pass() { echo "  ✓ $1"; }
fail() { echo "  ✗ $1" >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "[a] GET /health/ready → 200"
ready="$(curl -sS --max-time 60 -o /dev/null -w "%{http_code}" "$API_BASE/health/ready")"
[ "$ready" = "200" ] || fail "expected 200 on /health/ready (got $ready)"
pass "backend ready"

echo "[b] unauthenticated GET /admin/moderation-queue → 302 /admin/login"
anon="$(curl -sS -i "$API_BASE/admin/moderation-queue")"
echo "$anon" | head -1 | grep -q "302" || fail "expected 302 on unauthenticated GET (404 = route not mounted)"
echo "$anon" | grep -qi "^Location: /admin/login" || fail "missing Location: /admin/login"
pass "route mounted and auth-gated"

echo "[c] browser login (303) → capture __Host-admin_session cookie"
totp="$(oathtool --totp -b "$STAGING_TEST_TOTP_SECRET")"
login="$(curl -sS -i -c "$tmp/cookies.txt" \
    --data-urlencode "email=$STAGING_TEST_EMAIL" \
    --data-urlencode "password=$STAGING_TEST_PASSWORD" \
    --data-urlencode "totp=$totp" \
    "$API_BASE/admin/login")"
echo "$login" | head -1 | grep -qE "30[23]" || fail "expected 303 on browser login"
echo "$login" | grep -qi "^Set-Cookie: __Host-admin_session" || fail "missing Set-Cookie __Host-admin_session"
pass "login succeeded; session cookie captured"

echo "[d] GET /admin/moderation-queue → 200 + page and table"
code="$(curl -sS -o "$tmp/mq.html" -w "%{http_code}" -b "$tmp/cookies.txt" "$API_BASE/admin/moderation-queue")"
[ "$code" = "200" ] || fail "expected 200 on the moderation-queue GET (got $code)"
grep -q "<h2>Moderation Queue</h2>" "$tmp/mq.html" || fail "page heading missing"
grep -q 'id="moderation-queue-table"' "$tmp/mq.html" || fail "table container missing (the listing query did not render)"
grep -qE 'class="st reason">(username_flagged|csam_detected)<' "$tmp/mq.html" && fail "an owned-elsewhere trigger is listed"
rows="$(grep -c 'id="mq-' "$tmp/mq.html" || true)"
pass "listing rendered ($rows row(s) on the first page; no owned-elsewhere trigger)"

echo "[e] HTMX GET ?status=pending&trigger=anomaly_detection → 200 fragment"
code="$(curl -sS -o "$tmp/frag.html" -w "%{http_code}" -b "$tmp/cookies.txt" -H "HX-Request: true" \
    "$API_BASE/admin/moderation-queue?status=pending&trigger=anomaly_detection")"
[ "$code" = "200" ] || fail "expected 200 on the HTMX GET (got $code)"
grep -q 'id="moderation-queue-table"' "$tmp/frag.html" || fail "fragment missing the table container"
grep -qi "<html" "$tmp/frag.html" && fail "HTMX response carried the full layout"
grep -qE 'class="st reason">[a-z_0-9]+<' "$tmp/frag.html" && ! grep -q 'class="st reason">anomaly_detection<' "$tmp/frag.html" \
    && fail "trigger filter did not narrow the listing"
pass "fragment swap works and the trigger filter narrows"

echo "[f] GET /admin/ → 200 + Moderation queue quick-link card"
code="$(curl -sS -o "$tmp/index.html" -w "%{http_code}" -b "$tmp/cookies.txt" "$API_BASE/admin/")"
[ "$code" = "200" ] || fail "expected 200 on the dashboard (got $code)"
grep -q 'data-icon="gavel"' "$tmp/index.html" || fail "gavel icon (nav item / card) missing"
grep -q 'href="/admin/moderation-queue?status=pending"' "$tmp/index.html" || fail "Moderation queue card link missing"
pass "dashboard shows the Moderation queue card"

echo "[g] logout (cleanup)"
csrf="$(sed -n 's/.*name="csrf-token" content="\([^"]*\)".*/\1/p' "$tmp/index.html" | head -1)"
if [ -n "$csrf" ]; then
    curl -sS -o /dev/null -b "$tmp/cookies.txt" -H "X-CSRF-Token: $csrf" -X POST "$API_BASE/admin/logout" || true
    pass "logged out"
else
    pass "logout skipped (no csrf-token meta — non-fatal cleanup step)"
fi

echo "All admin-moderation-queue-viewer smoke checks passed against $API_BASE"
