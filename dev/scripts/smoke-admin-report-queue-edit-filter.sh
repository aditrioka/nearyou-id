#!/usr/bin/env bash
# Smoke test for `admin-report-queue-has-edit-history-filter` (#191) against a deployed
# backend (default: the staging branch deploy). Read-only apart from the login's own
# session + audit rows: it resolves nothing and needs no seeded report.
#
#   [a] GET /health/ready → 200
#   [b] unauthenticated GET /admin/reports → 302 /admin/login
#   [c] browser login (303) → __Host-admin_session cookie
#   [d] GET /admin/reports → 200, the "Has edit history" checkbox renders unchecked
#   [e] GET /admin/reports?has_edit_history=true → 200, the checkbox renders checked and
#       every listed report is a post target (the EXISTS over post_edits ran on the
#       admin_app pool: a missing grant would 500 here)
#   [f] HTMX GET ?status=pending&has_edit_history=true → 200 fragment (no layout); a
#       "Load older" link, if any, keeps has_edit_history=true
#   [g] logout (cleanup)
#
# Credentials come from the operator's macOS Keychain (service nearyou-staging-smoke-admin,
# accounts email / password / totp). They are read here, passed to curl through process
# substitution and to oathtool on stdin, so they never reach argv, the environment, disk
# or stdout.
#
# Usage: dev/scripts/smoke-admin-report-queue-edit-filter.sh [--api-base <url>]
# Each run spends one login against the #532 throttle (≤5 runs / 15 min per email).
set -euo pipefail

API_BASE="https://api-staging.nearyou.id"
if [ "${1:-}" = "--api-base" ]; then API_BASE="$2"; shift 2; fi

command -v oathtool >/dev/null 2>&1 || { echo "oathtool not installed (brew install oath-toolkit)"; exit 1; }
K() { security find-generic-password -s nearyou-staging-smoke-admin -a "$1" -w; }

pass() { echo "  ✓ $1"; }
fail() { echo "  ✗ $1" >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

echo "[a] GET /health/ready → 200"
ready="$(curl -sS --max-time 60 -o /dev/null -w "%{http_code}" "$API_BASE/health/ready")"
[ "$ready" = "200" ] || fail "expected 200 on /health/ready (got $ready)"
pass "backend ready"

echo "[b] unauthenticated GET /admin/reports → 302 /admin/login"
anon="$(curl -sS -i "$API_BASE/admin/reports?has_edit_history=true")"
echo "$anon" | head -1 | grep -q "302" || fail "expected 302 on unauthenticated GET"
echo "$anon" | grep -qi "^Location: /admin/login" || fail "missing Location: /admin/login"
pass "route auth-gated"

echo "[c] browser login (303) → capture __Host-admin_session cookie"
login="$(curl -sS -i -c "$tmp/cookies.txt" \
    --data-urlencode "email@"<(printf '%s' "$(K email)") \
    --data-urlencode "password@"<(printf '%s' "$(K password)") \
    --data-urlencode "totp@"<(printf '%s' "$(K totp | oathtool --totp -b -)") \
    "$API_BASE/admin/login")"
echo "$login" | head -1 | grep -qE "30[23]" || fail "expected 303 on browser login"
echo "$login" | grep -qi "^Set-Cookie: __Host-admin_session" || fail "missing Set-Cookie __Host-admin_session"
pass "login succeeded; session cookie captured"

echo "[d] GET /admin/reports → 200 + unchecked edit-history checkbox"
code="$(curl -sS -o "$tmp/all.html" -w "%{http_code}" -b "$tmp/cookies.txt" "$API_BASE/admin/reports")"
[ "$code" = "200" ] || fail "expected 200 on the report-queue GET (got $code)"
grep -q 'name="has_edit_history" value="true">' "$tmp/all.html" || fail "unchecked has_edit_history checkbox missing (old build?)"
all="$(grep -c 'class="rcard' "$tmp/all.html" || true)"
pass "listing rendered with the checkbox ($all card(s) on the first page)"

echo "[e] GET /admin/reports?has_edit_history=true → 200, checked, post targets only"
code="$(curl -sS -o "$tmp/edited.html" -w "%{http_code}" -b "$tmp/cookies.txt" "$API_BASE/admin/reports?has_edit_history=true")"
[ "$code" = "200" ] || fail "expected 200 with the filter on (got $code)"
grep -q 'name="has_edit_history" value="true" checked>' "$tmp/edited.html" || fail "checkbox not checked while the filter is on"
grep -qE 'class="st info">(reply|user|chat_message)<' "$tmp/edited.html" && fail "a non-post target is listed with the filter on"
edited="$(grep -c 'class="rcard' "$tmp/edited.html" || true)"
[ "$edited" -le "$all" ] || fail "the filter widened the first page ($edited > $all)"
pass "filter applied ($edited report(s) on edited posts on the first page)"

echo "[f] HTMX GET ?status=pending&has_edit_history=true → 200 fragment"
code="$(curl -sS -o "$tmp/frag.html" -w "%{http_code}" -b "$tmp/cookies.txt" -H "HX-Request: true" \
    "$API_BASE/admin/reports?status=pending&has_edit_history=true")"
[ "$code" = "200" ] || fail "expected 200 on the HTMX GET (got $code)"
grep -q 'id="reports-table"' "$tmp/frag.html" || fail "fragment missing the table container"
grep -qi "<html" "$tmp/frag.html" && fail "HTMX response carried the full layout"
if grep -q 'class="pagination-older"' "$tmp/frag.html"; then
    grep -q 'href="/admin/reports?status=pending&amp;has_edit_history=true&amp;cursor=' "$tmp/frag.html" \
        || fail "Load older link dropped the filters"
fi
pass "fragment swap works with the filters composed"

echo "[g] logout (cleanup)"
csrf="$(sed -n 's/.*name="csrf-token" content="\([^"]*\)".*/\1/p' "$tmp/all.html" | head -1)"
if [ -n "$csrf" ]; then
    curl -sS -o /dev/null -b "$tmp/cookies.txt" -H "X-CSRF-Token: $csrf" -X POST "$API_BASE/admin/logout" || true
    pass "logged out"
else
    pass "logout skipped (no csrf-token meta — non-fatal cleanup step)"
fi

echo "All admin-report-queue-has-edit-history-filter smoke checks passed against $API_BASE"
