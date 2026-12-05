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
#   3. Through Cloudflare, cross-path. Right after spray 1 fills the bucket of its egress
#      IP (E1), open fresh connections through Cloudflare. Each first reads
#      `/cdn-cgi/trace` (its egress IP as Cloudflare sees it), then sends `/health/live`
#      on the same connection. The NAT rotates per connection; once one leaves from E1,
#      its `/health/live` must be 429, the same real-IP bucket. A 200 there means the
#      Cloudflare path keys on something else, i.e. the Cloudflare edge IP (a
#      slot/Transform-Rule mismatch). E1 comes from Cloud Run's request log (read-only
#      gcloud) only when no 429 shows up, to tell a FAIL from an INCONCLUSIVE run.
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
GHS_IP="$(dig +short ghs.googlehosted.com A 2>/dev/null | grep -E '^[0-9.]+$' | head -1 || true)"
[[ -n "$GHS_IP" ]] || { echo "FAIL: could not resolve ghs.googlehosted.com (dig)"; exit 1; }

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

# spray + verdict; $1 label, then spray args. The bucket is empty after drain(), so the
# first 429 must come by request 61; a later one means some requests were not counted
# against this client (e.g. keyed on a rotating value).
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
  if [[ "$hit" -gt 61 ]]; then
    echo "FAIL [$label]: first 429 at request $hit, after 61: not every request hit one bucket"; exit 1
  fi
  echo "ok [$label]: rate-limited at request $hit ($((SECONDS - start)) s) despite rotating forged headers"
}

drain() { echo "Waiting 65 s for the bucket to drain…"; sleep 65; }

# Phase 3. Must run within ~50 s of phase 1 (the window keeps E1's bucket full).
cross_path() {
  local deadline=$((SECONDS + 45)) out ip code seen="" e1
  while ((SECONDS < deadline)); do
    out="$(curl -4 -s --max-time 10 "$API/cdn-cgi/trace" \
      --next -4 -s -o /dev/null -w 'status=%{http_code}\n' --max-time 10 \
      -H "User-Agent: smoke-530-cross" -H "X-Forwarded-For: 198.51.100.250" \
      -H "CF-Connecting-IP: 203.0.113.250" "$API/health/live" || true)"
    ip="$(sed -n 's/^ip=//p' <<<"$out")"
    code="$(sed -n 's/^status=//p' <<<"$out")"
    seen="$seen $ip=$code"
    if [[ "$code" == "429" ]]; then
      echo "ok [through Cloudflare]: a connection from $ip got 429: it shares the direct-path real-IP bucket"
      return 0
    fi
  done
  echo "No Cloudflare connection hit the full bucket; attempts (egress=status):$seen"
  query="resource.type=\"cloud_run_revision\" AND httpRequest.userAgent=\"smoke-530-direct\" AND timestamp>=\"$phase1_start\""
  if e1="$(perl -e 'alarm 120; exec @ARGV or exit 127' gcloud logging read "$query" --project="$PROJECT" \
      --limit=5 --format='value(httpRequest.remoteIp)' 2>/dev/null | sort -u | head -1)" && [[ -n "$e1" ]]; then
    if [[ " $seen " == *" $e1=200 "* ]]; then
      echo "FAIL [through Cloudflare]: a connection from the direct spray's IP $e1 got 200:" \
        "the Cloudflare path is not keyed on the real client (slot / Transform Rule mismatch?)"
      exit 1
    fi
    echo "INCONCLUSIVE: no Cloudflare connection left from the direct spray's IP $e1; rerun"; exit 2
  fi
  echo "INCONCLUSIVE: gcloud unavailable to look up the direct spray's IP; rerun"; exit 2
}

echo "mode=$MODE origin=$ORIGIN api=$API ghs=$GHS_IP"
curl -4 -s -o /dev/null --max-time 15 "$ORIGIN/health/live" || true # wake the origin
drain
phase1_start=$(date -u +%Y-%m-%dT%H:%M:%SZ)
phase "direct run.app" "$ORIGIN" direct
cross_path
drain
# -k: test routing, not Google's managed certificate (an attacker would skip it too).
phase "direct domain mapping" "$API" ghs --resolve "$HOST:443:$GHS_IP" -k
echo "PASS"
