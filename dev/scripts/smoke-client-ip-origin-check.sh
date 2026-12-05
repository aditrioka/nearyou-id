#!/usr/bin/env bash
# Staging smoke for `client-ip-origin-secret` (#530): the IP-axis limiter keys on the
# caller's real IP whether the request comes through Cloudflare or straight to the
# Cloud Run origin with forged headers.
#
# Probe: the /health/* limiter (60 req/min per client IP, both endpoints share the
# bucket — HealthRoutes.kt).
#   1. Direct origin: up to 70 GETs, each with a different forged X-Forwarded-For and
#      (enforced mode) a different forged CF-Connecting-IP. A 429 by request 61 proves
#      the forged values were ignored and the key is the hop Google's front end appends
#      (your real IP). No 429 = forged headers honoured (or the limiter is fail-soft).
#   2. Immediately one GET through Cloudflare. A 429 proves the Cloudflare path keys on
#      the same real IP (trusted CF-Connecting-IP). A 200 = it keyed on a Cloudflare edge
#      IP instead: origin secret / Transform Rule mismatch.
#
# Usage:
#   dev/scripts/smoke-client-ip-origin-check.sh             # slot + Transform Rule live
#   dev/scripts/smoke-client-ip-origin-check.sh --unset     # slot not provisioned yet:
#                                                            # forge X-Forwarded-For only
# Env overrides: API (default https://api-staging.nearyou.id),
#                ORIGIN (default: the staging *.run.app URL).
# Needs no secret and prints none. Uses IPv4 on both paths so they share one client IP.
set -euo pipefail

API="${API:-https://api-staging.nearyou.id}"
ORIGIN="${ORIGIN:-https://nearyou-backend-staging-gswrppbqaa-as.a.run.app}"
MODE="enforced"
[[ "${1:-}" == "--unset" ]] && MODE="unset"

code() { curl -4 -s -o /dev/null -w '%{http_code}' --max-time 15 "$@"; }

echo "mode=$MODE origin=$ORIGIN api=$API"
echo "Waking the origin, then waiting 65 s so earlier /health traffic ages out of the bucket…"
code "$ORIGIN/health/live" >/dev/null || true
sleep 65

limited_at=""
for i in $(seq 1 70); do
  args=(-H "X-Forwarded-For: 198.51.100.$i")
  [[ "$MODE" == "enforced" ]] && args+=(-H "CF-Connecting-IP: 203.0.113.$i")
  status=$(code "${args[@]}" "$ORIGIN/health/live")
  if [[ "$status" == "429" ]]; then limited_at=$i; break; fi
  [[ "$status" == "200" ]] || { echo "FAIL: direct request $i returned $status"; exit 1; }
done
if [[ -z "$limited_at" ]]; then
  echo "FAIL: 70 direct requests with forged headers were never rate-limited."
  echo "      Forged values are being honoured, or the limiter is fail-soft (check Redis)."
  exit 1
fi
echo "ok: direct origin rate-limited at request $limited_at despite rotating forged headers"

status=$(code "$API/health/live")
if [[ "$status" != "429" ]]; then
  echo "FAIL: request through Cloudflare returned $status, not 429 — it did not share the"
  echo "      real-IP bucket. Check the X-Origin-Verify Transform Rule matches the slot."
  exit 1
fi
echo "ok: Cloudflare path shares the bucket (429) — both paths key on the real client IP"
echo "PASS"
