#!/usr/bin/env bash
# Smoke test for `admin-username-history-filters` against a deployed backend (default:
# the staging branch deploy). Read-only apart from the login's own session + audit rows:
# every request is a GET, so it releases, approves and rejects nothing.
#
#   [a] GET /health/ready → 200
#   [b] unauthenticated GET /admin/username-oversight?user=x → 302 /admin/login
#   [c] browser login (303) → __Host-admin_session cookie
#   [d] GET /admin/username-oversight → 200, the history card renders the User, From
#       and To inputs (an old build lacks them)
#   [e] by-user filter: the first listed history row's username as ?user= → 200, and
#       every row on the filtered page belongs to that user (skipped when staging has
#       no history rows)
#   [f] no-match filter (?user=<random>&from&to) → 200, the empty-state copy, the form
#       echoes the dates, and the chips list the active filters
#   [g] malformed + out-of-range dates (?from=not-a-date&to=+999999999-12-31) → 200,
#       never a 5xx, and both date inputs render empty (the filters were ignored)
#   [h] HTMX GET with filters → 200 fragment (no layout); a history "Load older" link,
#       if any, keeps the filters
#   [i] logout (cleanup)
#
# Credentials come from the operator's macOS Keychain (service nearyou-staging-smoke-admin,
# accounts email / password / totp). They are read here, passed to curl through process
# substitution and to oathtool on stdin, so those Keychain credentials never reach argv, the environment, disk
# or stdout.
#
# Usage: dev/scripts/smoke-admin-username-history-filters.sh [--api-base <url>]
# Each run spends one login against the #532 throttle (≤5 runs / 15 min per email).
set -euo pipefail

API_BASE="https://api-staging.nearyou.id"
if [ "${1:-}" = "--api-base" ]; then API_BASE="$2"; shift 2; fi
ROUTE="$API_BASE/admin/username-oversight"

command -v oathtool >/dev/null 2>&1 || { echo "oathtool not installed (brew install oath-toolkit)"; exit 1; }
K() { security find-generic-password -s nearyou-staging-smoke-admin -a "$1" -w; }

pass() { echo "  ✓ $1"; }
fail() { echo "  ✗ $1" >&2; exit 1; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# The username_history card: from its heading up to the next card (the 30-day hold).
history_of() { awk '/username_history \(read-only\)/{on=1} /30-day hold/{on=0} on' "$1"; }
# The user cell of each history row is a link to /admin/users?q=<username>.
row_users() { history_of "$1" | sed -n 's/.*<a href="\/admin\/users?q=[^"]*">\([^<]*\)<\/a>.*/\1/p'; }

get() { # get <outfile> <query> [extra curl args…] → prints the HTTP status
    local out="$1" query="$2"; shift 2
    curl -sS -o "$out" -w "%{http_code}" -b "$tmp/cookies.txt" "$@" "$ROUTE?$query"
}

echo "[a] GET /health/ready → 200"
ready="$(curl -sS --max-time 60 -o /dev/null -w "%{http_code}" "$API_BASE/health/ready")"
[ "$ready" = "200" ] || fail "expected 200 on /health/ready (got $ready)"
pass "backend ready"

echo "[b] unauthenticated GET /admin/username-oversight?user=x → 302 /admin/login"
anon="$(curl -sS -i "$ROUTE?user=x&from=2026-01-01")"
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

echo "[d] GET /admin/username-oversight → 200 + the user/date filter inputs"
code="$(get "$tmp/all.html" "")"
[ "$code" = "200" ] || fail "expected 200 on the oversight GET (got $code)"
history_of "$tmp/all.html" > "$tmp/all-history.html"
grep -q 'name="user"' "$tmp/all-history.html" || fail "User filter input missing (old build?)"
grep -q 'type="date" name="from"' "$tmp/all-history.html" || fail "From date input missing"
grep -q 'type="date" name="to"' "$tmp/all-history.html" || fail "To date input missing"
all_rows="$(row_users "$tmp/all.html" | wc -l | tr -d ' ')"
pass "history card renders the filters ($all_rows linked row(s) on the first page)"

echo "[e] by-user filter → every row belongs to that user"
first_user="$(row_users "$tmp/all.html" | head -1)"
if [ -n "$first_user" ]; then
    code="$(get "$tmp/user.html" "" -G --data-urlencode "user=$first_user")"
    [ "$code" = "200" ] || fail "expected 200 with ?user= (got $code)"
    row_users "$tmp/user.html" > "$tmp/user-rows.txt"
    [ -s "$tmp/user-rows.txt" ] || fail "the by-user filter dropped the user's own row"
    grep -vqxF -- "$first_user" "$tmp/user-rows.txt" && fail "a row of another user is listed under ?user="
    pass "by-user filter applied ($(wc -l < "$tmp/user-rows.txt" | tr -d ' ') row(s), all one user)"
else
    pass "skipped: no linked history row on staging to filter by"
fi

echo "[f] no-match filter → empty state, echoed dates, chips"
nomatch="smoke_nomatch_$(od -An -N6 -tx1 /dev/urandom | tr -d ' \n')"
code="$(get "$tmp/none.html" "user=$nomatch&from=2026-01-01&to=2026-01-31")"
[ "$code" = "200" ] || fail "expected 200 on the no-match filter (got $code)"
history_of "$tmp/none.html" > "$tmp/none-history.html"
grep -q "No username history matches the current filters." "$tmp/none-history.html" || fail "empty-state copy missing"
grep -q 'name="from" value="2026-01-01"' "$tmp/none-history.html" || fail "From input did not echo the filter"
grep -q 'name="to" value="2026-01-31"' "$tmp/none-history.html" || fail "To input did not echo the filter"
grep -q '<span class="pill">from: 2026-01-01</span>' "$tmp/none-history.html" || fail "active-filter chip missing"
pass "no-match filter renders the empty state with the filters kept"

echo "[g] malformed + out-of-range dates → 200, filters ignored"
code="$(get "$tmp/bad.html" "from=not-a-date&to=%2B999999999-12-31")"
[ "$code" = "200" ] || fail "expected 200 on malformed dates (got $code — a 5xx means the year guard is missing)"
history_of "$tmp/bad.html" > "$tmp/bad-history.html"
grep -q 'name="from" value=""' "$tmp/bad-history.html" || fail "a malformed From was echoed instead of ignored"
grep -q 'name="to" value=""' "$tmp/bad-history.html" || fail "an out-of-range To was echoed instead of ignored"
pass "malformed dates ignored, no error"

echo "[h] HTMX GET with filters → 200 fragment"
code="$(get "$tmp/frag.html" "from=2020-01-01&to=2099-12-31" -H "HX-Request: true")"
[ "$code" = "200" ] || fail "expected 200 on the HTMX GET (got $code)"
grep -q 'id="username-oversight"' "$tmp/frag.html" || fail "fragment missing the #username-oversight container"
grep -qi "<html" "$tmp/frag.html" && fail "HTMX response carried the full layout"
if history_of "$tmp/frag.html" | grep -q 'class="pagination-older"'; then
    history_of "$tmp/frag.html" | grep -q 'href="/admin/username-oversight?history_cursor=[^"]*&amp;from=2020-01-01&amp;to=2099-12-31"' \
        || fail "history Load older link dropped the filters"
    pass "fragment swap works; Load older keeps the filters"
else
    pass "fragment swap works (one page only, no Load older link to check)"
fi

echo "[i] logout (cleanup)"
csrf="$(sed -n 's/.*name="csrf-token" content="\([^"]*\)".*/\1/p' "$tmp/all.html" | head -1)"
if [ -n "$csrf" ]; then
    curl -sS -o /dev/null -b "$tmp/cookies.txt" -H "X-CSRF-Token: $csrf" -X POST "$API_BASE/admin/logout" || true
    pass "logged out"
else
    pass "logout skipped (no csrf-token meta — non-fatal cleanup step)"
fi

echo "All admin-username-history-filters smoke checks passed against $API_BASE"
