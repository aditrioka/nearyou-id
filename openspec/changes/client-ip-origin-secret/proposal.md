## Why

`api-staging.nearyou.id` has been Cloudflare-proxied since 2026-12-04 (the infra half of #530), but the Cloud Run origin is still reachable directly (`*.run.app`, or `ghs.googlehosted.com` with a `Host` override). A client that skips Cloudflare can send any `CF-Connecting-IP` (or a forged first `X-Forwarded-For` entry), and `ClientIpExtractor` trusts both. That defeats every IP-axis limiter (signin / signup / refresh, health, admin login, CSAM webhook) and lets `login_events.ip` and the admin audit `ip` columns be forged.

A check that the request came from a Cloudflare IP range is not enough. A Worker on *any* Cloudflare account can fetch our origin with a `CF-Connecting-IP` of its choosing, and that request arrives from a Cloudflare range. Only a secret that our own zone injects proves the header was set by our Cloudflare edge. This change ships the code half: the extractor trusts `CF-Connecting-IP` only when that secret matches, and its fallback becomes a hop the client cannot forge.

## What Changes

- **Origin secret.** A new Secret Manager slot `cloudflare-origin-secret` (env `CLOUDFLARE_ORIGIN_SECRET`, staging slot `staging-cloudflare-origin-secret`) is resolved once at boot via `SecretResolver.resolve(...)`. A Cloudflare Transform Rule on our zone (operator step) sets request header `X-Origin-Verify: <secret>` on traffic to the API host.
- **Trust gate.** With the slot set, `CF-Connecting-IP` is honoured only when `X-Origin-Verify` matches the secret, compared in constant time. The slot may hold two comma-separated values so a rotation never has a mismatch window. Without a match the header is ignored.
- **Fail-soft when unset.** If the slot is unset or blank, `CF-Connecting-IP` is still honoured, as it is today, and one WARN `event=client_ip_origin_secret_unset` is logged at boot. This keeps the rollout safe: the limiters never fall back to keying on Cloudflare edge IPs because the secret isn't wired yet.
- **Non-spoofable fallback** (**BREAKING** for the fallback rung only). When `CF-Connecting-IP` is not trusted, the IP is the **rightmost** `X-Forwarded-For` entry. That is the hop Google's front end appends, so the client cannot forge it. The first entry, which the client controls, is never used. After that come `origin.remoteAddress` (an IP string, no reverse-DNS lookup; it replaces `remoteHost`) and then `"unknown"`.
- **IP-literal validation.** `CF-Connecting-IP` and the XFF hop are used only if they are valid IPv4 or IPv6 literals. This reuses `InetSanitizer.isInetLiteral`, which never does a DNS lookup. Otherwise the next rung of the ladder applies.
- **Secret hygiene.** The `X-Origin-Verify` value is never logged, never put on a span, and never sent to Sentry. A test checks this.
- **Deploy wiring.** `deploy-staging.yml` gains the `CLOUDFLARE_ORIGIN_SECRET=staging-cloudflare-origin-secret:latest` mapping. That mapping makes deploys fail until the slot exists, so creating the slot is a **pre-merge operator step**.
- **Docs.** The `ClientIpExtractor` KDoc, the `InetSanitizer` KDoc ladder, docs/04 § Client IP origin, docs/05 § Client IP Extraction plus the admin-login #530 callout and the secret list, docs/07 (admin-login note + a Cloudflare origin-secret runbook), and docs/08 Pre-Phase-1 #39, its test line and the risk row.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `client-ip-extraction`: the precedence ladder gains the origin-secret trust gate, the rightmost-XFF-hop fallback (replacing first-entry), `remoteAddress` (replacing `remoteHost`), and IP-literal validation. The "Spoof-protection guidance" requirement becomes an enforced in-app check, with the fail-soft unset mode and the rotation format.
- `admin-login`: the concurrency-gate rationale in "Login POST is throttled per client IP and per submitted email" no longer claims the host is "not yet behind Cloudflare", and its field-forgery scenario forges through `User-Agent` (a non-IP `CF-Connecting-IP` can no longer reach the `ip` field). The audit-row IP scenario drops the stale `remoteHost` wording. The gate's behaviour is unchanged.
- `rate-limit-infrastructure`: the IP-keyed caller convention cites the new ladder instead of "read from `CF-Connecting-IP`".
- `client-ip-extraction` (lint): `RawXForwardedForRule` also flags `CF-Connecting-IP` literals, `HttpHeaders.XForwardedFor`, and the Ktor forwarded-headers plugins, each of which would bypass the gate.

## Impact

- **Code:** `backend/ktor/src/main/kotlin/id/nearyou/app/common/ClientIpExtractor.kt` (plugin becomes configurable), `Application.kt` (passes the resolved secret and the staging/production alert flag at install), `admin/auth/InetSanitizer.kt` + `AdminAuditLogger.kt` + `AdminLoginRoutes.kt` (comments only), `lint/detekt-rules/.../RawXForwardedForRule.kt` (wider match).
- **Tests:** `ClientIpExtractorTest` covers spoof / match / mismatch / unset / rotation / IPv6 / malformed / InetSanitizer / secret hygiene. Existing route tests that send an IP-literal `CF-Connecting-IP` without installing the plugin keep passing, because the plugin-less accessor path stays in unset mode. `AdminLoginThrottleTest`'s field-forgery test sent a non-IP `CF-Connecting-IP`, which the ladder now rejects; it forges through `User-Agent` instead, plus a negative test. The Sentry test fixture gains `rawItems` (the serialized envelope) for the hygiene check.
- **CI/deploy:** `.github/workflows/deploy-staging.yml` adds one `--set-secrets` entry.
- **Operator (pre-merge):** create the `staging-cloudflare-origin-secret` slot and grant it to the runtime SA, then add the Cloudflare Transform Rule with the same value. The value is never printed.
- **No migration, no wire-contract change, no mobile or admin UI change.** IP-keyed limiter keys keep their shape (`IpHasher.hash(call.clientIp)`); only the resolved value becomes trustworthy.
