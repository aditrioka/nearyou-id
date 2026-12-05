#!/usr/bin/env bash
# Staging smoke for `client-ip-origin-secret` (#530): the IP-axis limiter keys on the
# caller's real IP, through Cloudflare and on both direct-to-origin bypass paths.
#
# Probe: the /health/* limiter (60 req/min per client IP; both endpoints share the
# bucket, HealthRoutes.kt). Each spray is ONE curl process on ONE kept-alive connection
# (`--next`), so every request leaves from the same public IP even on a carrier-grade
# NAT that picks a new egress IP per connection. Every request forges TWO
# `X-Forwarded-For` lines and (default mode) a `CF-Connecting-IP`, all rotating per
# request. A 429 by request 61 means the forgeries were ignored.
#   1. Direct `*.run.app`.
#   2. Direct domain mapping: `ghs.googlehosted.com` with the API host name (`--resolve`).
#      A failure on 1 or 2 means a forged value was honoured: the slot is unset (default
#      mode), or Google's front end does not append exactly one hop at the end of the
#      XFF list (the hop-depth assumption, docs/05 § Client IP Extraction).
#   3. Through Cloudflare. A 429 proves the Cloudflare path keys on one stable value per
#      client. It would NOT be conclusive if the app keyed on a Cloudflare edge IP (a
#      slot/Transform-Rule mismatch) and Cloudflare reused one edge IP, so the script
#      then counts the distinct edge IPs Cloud Run logged for the spray (read-only
#      gcloud). More than one edge IP + a 429 = keyed on the real client.
#
# Usage:
#   dev/scripts/smoke-client-ip-origin-check.sh          # slot + Transform Rule live
#   dev/scripts/smoke-client-ip-origin-check.sh --unset  # slot not provisioned yet:
#                                                        # forge X-Forwarded-For only
# Env overrides: API (default https://api-staging.nearyou.id), ORIGIN (the staging
# *.run.app URL), PROJECT (nearyou-staging). Needs no secret and prints none.
set -euo pipefail

API="${API:-https://api-staging.nearyou.id}"
ORIGIN="${ORIGIN:-https://nearyou-backend-staging-gswrppbqaa-as.a.run.app}"
PROJECT="${PROJECT:-nearyou-staging}"
MODE="enforced"
[[ "${1:-}" == "--unset" ]] && MODE="unset"
N=70
HOST="${API#https://}"
GHS_IP="$(dig +short ghs.googlehosted.com A | grep -E '^[0-9.]+$' | head -1)"

# One curl, one connection, N requests. Prints the index of the first 429, "" when
# none, or ERR:<index>:<status> on anything else (000 = connection error/timeout).
spray() {
  local url="$1" tag="$2" args=() i codes
  shift 2
  for i in $(seq 1 "$N"); do
    [[ $i -gt 1 ]] && args+=(--next)
    args+=(-4 -s -o /dev/null -w '%{http_code}\n' --max-time 15 "$@"
      -H "X-Forwarded-For: 198.51.100.$i" -H "X-Forwarded-For: 192.0.2.$i"
      -H "User-Agent: smoke-530-$tag")
    [[ "$MODE" == "enforced" ]] && args+=(-H "CF-Connecting-IP: 203.0.113.$i")
    args+=("$url/health/live")
  done
  codes="$(curl "${args[@]}" || true)"
  awk '$1=="429"{print NR; exit} $1!="200"{print "ERR:" NR ":" $1; exit}' <<<"$codes"
}

# spray + verdict; $1 label, then spray args.
phase() {
  local label="$1" hit start=$SECONDS
  shift
  hit="$(spray "$@")"
  case "$hit" in
    "") echo "FAIL [$label]: $N requests in $((SECONDS - start)) s, never rate-limited." \
          "A forged value was honoured (slot unset / XFF hop depth), or the spray ran" \
          "slower than 60 req/min."; exit 1 ;;
    ERR:*) echo "FAIL [$label]: unexpected status ($hit)"; exit 1 ;;
  esac
  echo "ok [$label]: rate-limited at request $hit ($((SECONDS - start)) s) despite rotating forged headers"
}

drain() { echo "Waiting 65 s for the bucket to drain…"; sleep 65; }

echo "mode=$MODE origin=$ORIGIN api=$API ghs=$GHS_IP"
curl -4 -s -o /dev/null --max-time 15 "$ORIGIN/health/live" || true # wake the origin
drain
phase "direct run.app" "$ORIGIN" direct
drain
phase "direct domain mapping" "$API" ghs --resolve "$HOST:443:$GHS_IP"
drain
start=$(date -u +%Y-%m-%dT%H:%M:%SZ)
phase "through Cloudflare" "$API" cloudflare

query="resource.type=\"cloud_run_revision\" AND httpRequest.userAgent=\"smoke-530-cloudflare\" AND timestamp>=\"$start\""
sleep 10 # log ingestion lag
if edges=$(perl -e 'alarm 120; exec @ARGV' gcloud logging read "$query" --project="$PROJECT" \
    --limit=200 --format='value(httpRequest.remoteIp)' 2>/dev/null | sort -u | grep -c .); then
  echo "Cloud Run saw the Cloudflare spray from $edges distinct edge IP(s)"
  if [[ "$edges" -lt 2 ]]; then
    echo "INCONCLUSIVE: fewer than two edge IPs; rerun (an edge-IP key can't be ruled out)"; exit 2
  fi
else
  echo "NOTE: gcloud unavailable; confirm >1 distinct edge IP yourself:"
  echo "  gcloud logging read '$query' --project=$PROJECT --format='value(httpRequest.remoteIp)' | sort -u"
fi
echo "PASS"
