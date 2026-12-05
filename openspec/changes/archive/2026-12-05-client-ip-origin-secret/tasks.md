## 1. Extractor

- [x] 1.1 Make `ClientIpExtractorPlugin` configurable (`originSecret: String?`). At install, split the value on `,`, trim, drop blanks and keep SHA-256 digests only. Emit one WARN `event=client_ip_origin_secret_unset` (slot name only) when nothing remains.
- [x] 1.2 Trust gate: exactly one `X-Origin-Verify` value, SHA-256 compared with `MessageDigest.isEqual` against every digest without short-circuiting. An unset gate trusts `CF-Connecting-IP`. The plugin-less `call.clientIp` accessor resolves in unset mode.
- [x] 1.3 Ladder: trusted single-valued `CF-Connecting-IP` that is an IP literal → rightmost entry across all `X-Forwarded-For` lines when it is an IP literal (never an earlier entry) → `origin.remoteAddress` → `"unknown"`. Literal check = `InetSanitizer.isInetLiteral`. Add a `ponytail:` comment on the hop depth (BARU-1b LB moves it to second from right).
- [x] 1.4 Rewrite the `ClientIpExtractor` KDoc: ladder, gate, fail-soft unset mode, rotation, hop-depth note; cite docs/05 § Client IP Extraction and the docs/07 runbook.
- [x] 1.5 `Application.module()`: `install(ClientIpExtractorPlugin) { originSecret = otelSecrets.resolve("cloudflare-origin-secret") }`, and update the install comment.
- [x] 1.6 Update the `InetSanitizer` KDoc ladder text (found-while: it still describes first-XFF → remoteHost).
- [x] 1.7 (review) `alertIfUnset`: log the unset slot at ERROR (Sentry) when `ktor.environment` is staging/production; clear the raw `originSecret` from the plugin config after digesting.
- [x] 1.8 (review) `RawXForwardedForRule` also flags `CF-Connecting-IP` literals, `HttpHeaders.XForwardedFor`, and `XForwardedHeaders` / `ForwardedHeaders` references (imports skipped); message points at § Client IP Extraction. Rule tests for each.
- [x] 1.9 (review round 2) `InetSanitizer.isInetLiteral` accepts IPv6 with an embedded IPv4 tail (`::ffff:1.2.3.4`); the tail must be a valid dotted quad and the first character hex or `:` (no DNS lookup possible). `RawXForwardedForRule` reports an aliased import of a forbidden name. The extractor KDoc carries the hop-depth note.

## 2. Tests (`ClientIpExtractorTest`)

- [x] 2.1 Spoof: slot set, no `X-Origin-Verify`, spoofed `CF-Connecting-IP` + XFF → rightmost hop.
- [x] 2.2 Mismatch → rightmost hop. Match → `CF-Connecting-IP` (with the CF edge as the XFF hop).
- [x] 2.3 Rotation pair: both values honoured. Blank header and duplicated header values (one correct) never match.
- [x] 2.4 Unset (null and blank slot): `CF-Connecting-IP` honoured; exactly one `event=client_ip_origin_secret_unset` WARN at install, naming no secret.
- [x] 2.5 Rightmost XFF entry (single line + multiple lines); first entry never returned.
- [x] 2.6 IPv6: trusted `CF-Connecting-IP` and rightmost XFF hop returned verbatim.
- [x] 2.7 Malformed: trusted non-literal `CF-Connecting-IP` → XFF hop; malformed rightmost XFF → remoteAddress (not an earlier entry); all sources invalid → `"unknown"`.
- [x] 2.8 Whitespace trimming, remoteAddress fallback, idempotence (existing tests, adapted to the new ladder).
- [x] 2.9 InetSanitizer path: non-literal ladder outputs map to the sentinel / NULL fallback.
- [x] 2.10 Secret hygiene: the plugin + `CallLogging` + `installKtorServerTelemetry(SpanRecorder pipeline)` + an ERROR-logging route under `SentryEventRecorder` show the secret in no log message/MDC, span attribute or Sentry event.
- [x] 2.11 Source pins: `Application.kt` installs the plugin with `resolve("cloudflare-origin-secret")`; `deploy-staging.yml` maps `CLOUDFLARE_ORIGIN_SECRET=staging-cloudflare-origin-secret:latest`.
- [x] 2.12 Run the existing route suites that send `CF-Connecting-IP` (SignInFlowTest, AdminLoginRouteTest, AdminLoginThrottleTest, AdminUserModerationRouteTest, HealthRoutesScenariosTest) and confirm they stay green unchanged.
- [x] 2.13 (review) `AdminLoginThrottleTest`: the field-forgery test forges through `User-Agent` (a non-IP `CF-Connecting-IP` no longer reaches `ip=`), plus a negative test that a non-IP `CF-Connecting-IP` never keys the IP tier. Plugin tests for the ERROR alert and the cleared config; the hygiene test scans the full serialized Sentry envelope (`SentryEventRecorder.rawItems`).
- [x] 2.14 (review round 2) Tests: the unset line is logged once per install across two requests (WARN and ERROR); the ERROR reaches a Sentry envelope and `SentryBootstrap.start` precedes the plugin install; the remoteAddress rung through the plugin (fake peer `10.9.8.7` / `peer.example`); hygiene positive controls (MDC `call_id`, a CallLogging line) plus span events; duplicate `X-Origin-Verify` in both orders; embedded-IPv4 IPv6 literals; admin login with a non-literal IP stores `0.0.0.0` in `admin_sessions.ip` and NULL in `admin_actions_log.ip`; the audit-row IP test carries an XFF edge hop; lint tests for `ForwardedHeaders`, aliased imports and the finding message.

## 3. Deploy wiring

- [x] 3.1 `.github/workflows/deploy-staging.yml`: add `CLOUDFLARE_ORIGIN_SECRET=staging-cloudflare-origin-secret:latest` to `--set-secrets`, with a comment that the slot must exist first (pre-merge operator step).

## 4. Docs

- [x] 4.1 docs/05 § Client IP Extraction: rewrite the ladder and the trust gate; update the admin-login "#530" callout, the "Authenticated user IP baseline" line, the § Security bullet, and the secrets list (`cloudflare-origin-secret`).
- [x] 4.2 docs/04 § Client IP origin (L74) and the staging secret-namespace example list.
- [x] 4.3 docs/07: replace the admin-login "#530" note; add a § Secret Management Runbook entry "Cloudflare origin secret": create from `openssl rand` in one pipe, grant the runtime SA, copy to the clipboard, add the Transform Rule, rotation (`NEW,OLD` → rule → `NEW`), rollback. The value is never printed.
- [x] 4.4 docs/08 Pre-Phase-1 #39 status, the Cloudflare IP extraction test line, and the XFF-spoof risk row.
- [x] 4.5 `dev/scripts/smoke-client-ip-origin-check.sh`: three sprays of 70 requests, each on one kept-alive connection (`curl --next`, so a carrier-grade NAT keeps one egress IP), each forging two rotating XFF lines (+ `CF-Connecting-IP`): direct `*.run.app` and direct domain mapping (`ghs.googlehosted.com` via `--resolve`), each reaching a 429 by request 61. Then a cross-path step: fill a bucket through Cloudflare (one connection, egress IP from `/cdn-cgi/trace`), then single direct requests on fresh connections until one gets 429 (the shared real-IP bucket). A 200 from that egress IP fails the smoke (read-only Cloud Logging lookup). `curl -4`; prints no secret.
- [x] 4.6 (review) Stale references: docs/00 cross-ref map, docs/04 subdomain map ("not yet behind Cloudflare"), `openspec/project.md` Client IP invariant, `AdminLoginRoutes` / `AdminAuditLogger` comments, `SignInFlowTest` comment; spec deltas for `rate-limit-infrastructure` (IP-keyed caller convention) and `admin-login` (audit-row IP scenario's `remoteHost`). docs/07 rotation runs in a subshell; design rollback wording matches docs/07 (comma-only version).

## 5. Gate + review

- [x] 5.1 `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` against fresh throwaway PG + Redis containers (docs/13 §5).
- [x] 5.2 Four-lens sub-agent review (general / security-and-invariant / OpenSpec format-and-correctness / test-coverage), at most two in flight. Apply findings and record the count in the PR body.

## 6. Staging verification

- [x] 6.1 Pre-mapping branch deploy (unset mode): `smoke-client-ip-origin-check.sh --unset` passes, and Cloud Logging shows the boot `event=client_ip_origin_secret_unset` line at ERROR (the live check of `alertIfUnset`), verifying the rightmost-hop + GFE-append assumption on both direct paths (two XFF lines included) and the Cloudflare path. If the deploy cannot be dispatched, this becomes an operator step in the PR body.
- [ ] 6.2 Operator, pre-merge: create the slot, the IAM grant and the Transform Rule (PR body). After the deploy that maps the slot, run the full smoke `dev/scripts/smoke-client-ip-origin-check.sh` (spoofed `CF-Connecting-IP` ignored on both direct paths; the Cloudflare path keys on the real client).
