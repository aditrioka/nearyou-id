## Context

`ClientIpExtractor` resolves `call.clientIp` with the ladder `CF-Connecting-IP` → first `X-Forwarded-For` entry → `origin.remoteHost` → `"unknown"`. Every IP-axis limiter keys on `IpHasher.hash(call.clientIp)`: signin, signup, refresh, health, admin login and the CSAM webhook. The login-history and admin-audit `ip` columns store it.

Measured on 2026-12-04, read-only, from staging Cloud Run request logs (`httpRequest.remoteIp`, service `nearyou-backend-staging`, asia-southeast1):

- Before the DNS record was proxied, `remoteIp` was the client's own address.
- Through Cloudflare, it is a Cloudflare edge address, and it changes from request to request for the same client (162.158.x, 104.22.x, 172.68.x, 172.71.x within two seconds).
- The container's socket peer (`origin.remoteHost`) is Cloud Run's internal link-local proxy address (`observability-otel-foundation` spec). It is never a client IP.
- Cloud Run's docs do not describe its `X-Forwarded-For` shape when no load balancer is in front. The external Application Load Balancer documents `EXISTING,CLIENT_IP,LB_IP`.

The working assumption is that Cloud Run without an LB appends exactly one entry, the connecting IP, after any client-supplied entries. The staging smoke in tasks §6 verifies it.

Two ways the current ladder can be spoofed once a client reaches the origin directly:

1. `CF-Connecting-IP` is trusted unconditionally.
2. The fallback takes the **first** XFF entry, which the client writes itself.

## Goals / Non-Goals

**Goals:**

- `call.clientIp` cannot be chosen by a client that reaches the origin without going through our Cloudflare zone.
- When `CF-Connecting-IP` is untrusted, the fallback is a hop the client cannot forge.
- The rollout is safe. No ordering of slot, Cloudflare rule and deploy makes the limiters key on Cloudflare edge IPs, which would put many users into one bucket, while the system is correctly configured.
- The secret never reaches logs, spans or Sentry.

**Non-Goals:**

- Blocking direct-origin traffic altogether. That is Cloud Run `--ingress` plus a load balancer, Cloud Armor or IAP, tracked as BARU-1b (Bucket 2, costs money). This change makes direct traffic harmless to the IP axis; it does not refuse it.
- Production wiring. There is no production deploy workflow yet. The slot name and runbook are environment-neutral, so production reuses them at its first tag-deploy.
- Cloudflare WAF or rate rules (docs/08 #39 "pre-launch Cloudflare rate rules"). Separate work.

## Decisions

### D1 — Trust gate = a secret header injected by our zone (option b), not a Cloudflare IP-range check (option a)

**Choice:** a Cloudflare Transform Rule on the `nearyou.id` zone sets the static request header `X-Origin-Verify: <secret>` for `http.host eq "api-staging.nearyou.id"`. The extractor honours `CF-Connecting-IP` only when `X-Origin-Verify` matches the `cloudflare-origin-secret` slot.

**Why not (a), "trust only when the GFE-appended XFF hop is inside Cloudflare's published ranges":**

- Cloudflare's own header reference says that when a **Worker fetches a non-Cloudflare origin, the Worker script controls the client-IP headers**, `CF-Connecting-IP` included.
- So anyone with a free Cloudflare account can deploy a Worker that fetches our `*.run.app` URL with any `CF-Connecting-IP` they choose. The request arrives from a Cloudflare range, and (a) would trust it.
- The fixed Worker address `2a06:98c0:3600::103` is pinned only for Cloudflare-to-Cloudflare cross-zone subrequests. It does not help here.

**Why (b) holds:**

- The secret is known only to our zone's rule and to Secret Manager.
- Cloudflare forbids customers from setting `cf-*` request headers. It overwrites `CF-Connecting-IP` on every proxied request, and our Transform Rule overwrites any client-sent `X-Origin-Verify`.
- A Worker on another account that fetches `api-staging.nearyou.id` (cross-zone) does get our header injected, but `CF-Connecting-IP` is then pinned to `2a06:98c0:3600::103`. All such traffic shares one bucket.

**Range check dropped.** With (b), the IP-range check adds nothing the secret does not already prove, so it is not added. That leaves no vendored range list to refresh.

**Cost:** two operator steps (the slot and the Transform Rule), plus one `--set-secrets` mapping. No money.

### D2 — Fallback = rightmost XFF hop, then `remoteAddress`, then `"unknown"`

When `CF-Connecting-IP` is not trusted, the client IP is the **last** comma-separated entry across all `X-Forwarded-For` header lines (`headers.getAll`, joined). Google's front end appends that entry and the client cannot write it. The first entry is never used.

- **Through Cloudflare when trust fails** (slot set, header missing): the last entry is the Cloudflare edge IP. Correctly configured, that only happens to traffic that did not come through our zone (spoof attempts), so pooling those into edge-IP buckets is the intended outcome.
- **Load-balancer caveat:** the trusted-hop depth is 1, i.e. Cloud Run with no LB. An external Application Load Balancer appends `CLIENT_IP,LB_IP`, which moves the client hop to second from the right. BARU-1b must bump the depth. A `ponytail:` comment in the code names this ceiling.
- **`origin.remoteAddress` replaces `origin.remoteHost`** (found-while fix, same file). In Ktor 3.4.3 Netty, `remoteHost` calls `InetSocketAddress.getHostName()`, a blocking reverse-DNS lookup, while `remoteAddress` calls `getHostString()`, which does none. The value is also an IP literal, so `InetSanitizer` keeps it instead of discarding `"localhost"`.

### D3 — IP-literal validation reuses `InetSanitizer.isInetLiteral`

A trusted `CF-Connecting-IP` and the XFF hop are each used only when they are an IPv4 or IPv6 literal. The check is the existing `InetSanitizer.isInetLiteral`: charset pre-screen, then an `InetAddress` round-trip that can never trigger DNS. A malformed value drops to the next rung of the ladder. One validator, no second IP parser (Pattern Registry: reuse). It lives in `admin/auth` and is imported by `common/`; moving it would touch three writer files owned by other areas and is not worth the diff.

Values stay strings and are not normalised. IPv6 is returned exactly as received.

### D4 — Constant-time compare over SHA-256 digests, with a two-value rotation format

- At boot, the slot value is split on `,`, trimmed, and blanks are dropped. **Each value is kept only as its SHA-256 digest**, and the plugin clears the raw value from its config (Ktor keeps the plugin builder for the process lifetime), so the plain secret is not held by the plugin. The `CLOUDFLARE_ORIGIN_SECRET` env var still holds it, as for every Secret Manager-bound value.
- Per request: no header, or more than one `X-Origin-Verify` value, means no match. Otherwise `MessageDigest.isEqual(sha256(header), digest)` is evaluated against **every** configured digest without short-circuiting.
- Equal-length digests make the compare constant-time whatever the header's length; a raw `isEqual` on differing lengths returns early. The pattern mirrors `CsamWebhookRoutes` and `HashUtil` (`MessageDigest.isEqual`).
- **Rotation without a mismatch window:**
  1. Set the slot to `NEW,OLD` and redeploy.
  2. Switch the Cloudflare rule to `NEW`.
  3. Set the slot to `NEW` and redeploy.

  Without the two-value form, every request in the gap between steps 1 and 2 fails the check, and through Cloudflare that means keying on edge IPs (D2).

### D5 — Unset slot = today's behaviour (fail-soft), announced once at boot

If `SecretResolver.resolve("cloudflare-origin-secret")` returns null or blank, `CF-Connecting-IP` is still trusted, as it is today. That matches the project's `SecretResolver` convention: a null value is a fail-soft no-op. One `event=client_ip_origin_secret_unset` line is logged at plugin install: ERROR on `ktor.environment` staging/production (Sentry picks up ERROR logs, so a missing slot in a deployed environment alerts), WARN elsewhere.

Fail-closed was rejected: with the slot unset, every request through Cloudflare would key on the varying edge IP, the "many users in one bucket" outcome the rollout must never produce.

The D2 fallback (rightmost hop) applies in **both** modes. Changing it in unset mode cannot pool real users, because through Cloudflare `CF-Connecting-IP` is always present and trusted in that mode.

**Plugin-less accessor.** The `call.clientIp` accessor's defensive path, used when the plugin is not installed (only in tests), resolves in unset mode. Existing route tests that send an IP-literal `CF-Connecting-IP` without installing the plugin therefore keep their meaning. A test that sends a non-literal one now lands on the engine's `remoteAddress` (`localhost`) instead. Production installs the plugin at application level, before anything reads the attribute.

### D6 — Secret hygiene

Ktor cannot remove a header from an inbound request, so the guarantee is that no sink reads it:

- `CallLogging` uses the default format: method, path, status, no headers.
- `KtorServerTelemetry` is installed without `capturedRequestHeaders`.
- Sentry events come only from ERROR logs, with `sendDefaultPii=false` and no request integration.
- The extractor never logs the header or the secret, and its boot WARN names only the slot.

A test pins all of this. It drives a request carrying the secret through the plugin, `CallLogging`, the server-telemetry `SpanRecorder` pipeline and a `SentryEventRecorder` (an ERROR-logging route), then asserts the secret appears in no log message or MDC, no span attribute, and no Sentry event field.

### D7 — Header and slot names

- Header: `X-Origin-Verify` (the name is public, the value is secret).
- Slot: `cloudflare-origin-secret`, resolved through env `CLOUDFLARE_ORIGIN_SECRET`; staging slot `staging-cloudflare-origin-secret`.
- The value is `openssl rand -hex 32`. Hex is header-safe and never contains the `,` separator.

### Standards conformance

- **Backend layering (docs/11 §3.1):** the change stays in `common/` (an application plugin) and `Application.module()` wiring. No new layer, no new pattern.
- **Secrets:** resolved through `SecretResolver.resolve(<bare slot>)` at boot, bound by the deploy's `--set-secrets` (the project.md secrets invariant), following the existing `otelSecrets.resolve("sentry-backend-dsn")` precedent at the top of `module()`.
- **Constant-time compare:** the existing `MessageDigest.isEqual` pattern.
- **Client-IP invariant and `RawXForwardedForRule`:** unchanged. `ClientIpExtractor.kt` remains the single XFF reader.
- No Pattern-Registry concern gets a second pattern, so docs/11 needs no amendment.

### Cross-layer scope (docs/12)

Backend-only infrastructure capability. It has no wire field, no admin surface and no mobile surface: clients never see `clientIp`, and admin already shows the stored audit `ip`, which simply becomes trustworthy. No layer is deferred.

## Risks / Trade-offs

- **[Rule missing or mismatched while the slot is set]** Cloudflare traffic then fails the gate and keys on edge IPs: shared buckets, which means spurious 429s on signin/signup/health.
  → Mitigations:
  - The operator order is Transform Rule and slot **before** merge.
  - The rotation format (D4) removes the rotation window.
  - The staging smoke's cross-path step catches this state. It fills a bucket through Cloudflare (60 requests on one connection, whose egress IP `/cdn-cgi/trace` reports), then sends single direct `*.run.app` requests on fresh connections. The direct path keys on the egress IP (phase 1), so a direct 429 means the Cloudflare path filled a real-IP bucket. Under an edge-IP key no direct request can hit it, and a direct request from the same egress IP gets 200. Fresh connections are needed because the operator's carrier-grade NAT picks a new egress IP per connection. A plain spray through Cloudflare cannot tell the two keys apart: one client connection reaches the origin through one Cloudflare edge connection, so both the client IP and the edge IP stay constant.
  - Rollback: add a comma-only slot version (Secret Manager refuses an empty payload; `,` parses to no secrets) and redeploy, which returns to unset mode.
- **[XFF shape differs from the assumption]** For example, Cloud Run appends nothing (the rightmost entry would be client-supplied) or appends two hops (the rightmost would be a Google IP).
  → The smoke catches both: rotating spoofed XFF (two header lines) on both direct paths, `*.run.app` and the `ghs.googlehosted.com` domain mapping, must still reach a 429 by request 61. If the shape differs, the depth constant changes. The design does not depend on it otherwise.
- **[Slot unset in a deployed environment]** Fail-soft keeps today's spoofable behaviour.
  → Boot ERROR (Sentry) `event=client_ip_origin_secret_unset` on staging/production, plus the docs/07 runbook entry.
- **[Deploys fail before the slot exists]** `--set-secrets` against a missing secret fails the deploy.
  → Creating the slot is a pre-merge operator step in the PR body. The pre-archive branch deploy is dispatched from a commit before the mapping lands, or after the slot exists.
- **[Cross-zone Worker traffic]** It shares the `2a06:98c0:3600::103` bucket. That only throttles the sender. Acceptable.

## Migration Plan

1. Operator, pre-merge: create the slot from `openssl rand` in one pipe, grant it to the runtime SA, copy it to the clipboard, and create the Transform Rule. Exact commands are in the PR body and docs/07. The value is never printed.
2. Merge. The main deploy maps `CLOUDFLARE_ORIGIN_SECRET`, and enforcement starts with the rule already in place.
3. Smoke with `dev/scripts/smoke-client-ip-origin-check.sh`. It runs three 70-request sprays, each on one kept-alive connection, so a carrier-grade NAT keeps one egress IP. Each request rotates a spoofed `CF-Connecting-IP` and two `X-Forwarded-For` lines:
   - direct `*.run.app`, and direct domain mapping (`ghs.googlehosted.com` via `--resolve`): each must reach a 429 by request 61;
   - through Cloudflare, cross-path: fill a bucket through Cloudflare, then a direct request from the same public IP must get 429. That proves the Cloudflare path keys on the real client, not on an edge IP.

**Rollback:** add a comma-only slot version (docs/07), or drop the mapping, and redeploy, which gives unset mode (today's behaviour). Alternatively, toggle the DNS record back to DNS-only; the extractor then sees no secret, `CF-Connecting-IP` is distrusted, and the IP comes from the rightmost hop, which is the real client IP when traffic is not proxied.

## Open Questions

None blocking. The XFF hop-depth assumption is verified by the smoke rather than by documentation, since none exists.
