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
#   3. Through Cloudflare, cross-path. One Cloudflare connection reads `/cdn-cgi/trace`
#      (its egress IP E, as Cloudflare sees it), then sends 60 `/health/live`, filling
#      the bucket the app keys that path on. Then single direct `*.run.app` requests,
#      each on a fresh connection; the NAT rotates the egress IP per connection. Phase 1
#      proved the direct path keys on the egress IP, so a direct 429 means a real-IP
#      bucket was filled through Cloudflare: PASS. Under a Cloudflare edge-IP key (a
#      slot/Transform-Rule mismatch) no direct request can ever hit it. If none shows up
#      in ~45 s, Cloud Run's request log (read-only gcloud) tells FAIL (a direct request
#      from E got 200) from INCONCLUSIVE (none left from E).
#      Cloudflare answers 403 to a client-supplied `CF-Connecting-IP`, so this phase
#      forges `X-Forwarded-For` only.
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

# Phase 3 (see the header). Needs a drained bucket for every egress IP of the NAT pool.
cross_path() {
  local args=(-4 -s --max-time 10 "$API/cdn-cgi/trace") out e codes deadline start i code query hits
  for i in $(seq 1 60); do
    args+=(--next -4 -s -o /dev/null -w 'status=%{http_code}\n' --max-time 10
      -H "User-Agent: smoke-530-cf-fill" -H "X-Forwarded-For: 198.51.100.$i" "$API/health/live")
  done
  out="$(curl "${args[@]}" || true)"
  e="$(sed -n 's/^ip=//p' <<<"$out")"
  codes="$(sed -n 's/^status=//p' <<<"$out" | sort | uniq -c | tr -s ' ' | tr '\n' ',')"
  [[ -n "$e" && "$codes" == " 60 200," ]] || { echo "FAIL [through Cloudflare]: fill spray from '$e' got$codes"; exit 1; }
  echo "Filled the Cloudflare-path bucket from egress $e (60 x 200); probing direct connections…"
  start=$(date -u +%Y-%m-%dT%H:%M:%SZ)
  deadline=$((SECONDS + 45))
  while ((SECONDS < deadline)); do
    code="$(curl -4 -s -o /dev/null -w '%{http_code}' --max-time 10 -H "User-Agent: smoke-530-cf-probe" \
      -H "X-Forwarded-For: 198.51.100.251" "$ORIGIN/health/live" || true)"
    if [[ "$code" == "429" ]]; then
      echo "ok [through Cloudflare]: a direct connection got 429: the Cloudflare path filled a real-IP bucket"
      return 0
    fi
    sleep 1 # ≤ ~45 probes: even all on one other egress IP they stay under its cap of 60
  done
  query="resource.type=\"cloud_run_revision\" AND httpRequest.userAgent=\"smoke-530-cf-probe\" AND timestamp>=\"$start\""
  sleep 20 # log ingestion lag
  if hits="$(perl -e 'alarm 120; exec @ARGV or exit 127' gcloud logging read "$query" --project="$PROJECT" \
      --limit=500 --format='value(httpRequest.remoteIp,httpRequest.status)' 2>/dev/null | sort | uniq -c)"; then
    echo "Direct probes by egress IP and status:"; echo "$hits"
    if grep -qE "[[:space:]]$e[[:space:]]+200$" <<<"$hits"; then
      echo "FAIL [through Cloudflare]: direct probes from $e got 200 after that IP filled the Cloudflare" \
        "path: the Cloudflare path is not keyed on the real client (slot / Transform Rule mismatch?)"
      exit 1
    fi
    echo "INCONCLUSIVE: no direct probe left from $e; rerun"; exit 2
  fi
  echo "INCONCLUSIVE: no direct 429 and gcloud unavailable to tell why; rerun"; exit 2
}

echo "mode=$MODE origin=$ORIGIN api=$API ghs=$GHS_IP"
curl -4 -s -o /dev/null --max-time 15 "$ORIGIN/health/live" || true # wake the origin
drain
phase "direct run.app" "$ORIGIN" direct
drain
# -k: test routing, not Google's managed certificate (an attacker would skip it too).
phase "direct domain mapping" "$API" ghs --resolve "$HOST:443:$GHS_IP" -k
drain
cross_path
echo "PASS"
