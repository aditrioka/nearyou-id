## 0. Preflight

- [x] 0.1 Reconcile with the canonical docs: `docs/07` § Security Layer 2 is the only source; `docs/08` Open Decision #13 (IAP) is unchanged; the admin mockup board has no frame for an allowlist (frame 14 shows WebAuthn keys and sessions only).
- [x] 0.2 Operator decision relayed by the orchestrator (2026-12-15): configuration in a Secret Manager slot, with the audit row as the system actor.

## 1. Allowlist

- [x] 1.1 Add `admin/auth/AdminIpAllowlist.kt`: parse the slot value (off rules, commas, strict prefix digits, mapped entries refused, skipped entries logged by position), range matching for IPv4 and IPv6, canonical ranges, and the startup line (ERROR when unset on staging or production).
- [x] 1.2 Add the route-scoped guard plugin: `403`, fixed plain-text body, `Cache-Control: no-store`, WARN line with the client address and no path.
- [x] 1.3 Add the startup recording: advisory lock, read the newest row in a second statement, insert as the system actor with `clock_timestamp()` and the revision when the state differs, three tries, then fail-soft with an ERROR line.

## 2. Wiring

- [x] 2.1 `AdminModule.kt`: a required `ipAllowlist` parameter; install the guard on `route("/admin")` when it is on.
- [x] 2.2 `Application.kt`: resolve the bare slot, pass it to `admin(...)`, run the recording in the background on the admin pool, except when `ktor.environment` is `test`.
- [x] 2.3 `deploy-staging.yml`: map `ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest`.
- [x] 2.4 `CsamWebhookRoutes.kt`: a required `ipAllowlist` parameter; in the cookie branch only, refuse an address outside the list with `403` before the session lookup. `Application.kt` passes the same allowlist.
- [x] 2.5 `withAdminApp` and `AdminCsrfMiddlewareTest`: pass an allowlist (off by default).

## 3. Tests

- [x] 3.1 `AdminIpAllowlistTest` (no database): the off values, IPv4 and IPv6 boundaries, bare addresses, host bits, zero prefix, IPv4-mapped clients, malformed entries and their log lines, the startup line and its level, and the wiring, deploy and runbook pins.
- [x] 3.2 `AdminIpAllowlistGuardTest` (database): every registered admin route refused, session untouched, login spends no throttle budget and writes no row, allowed address, normalised paths, `unknown` address, spoofed headers, unmapped paths and methods, routes outside `/admin`, all-malformed value, reopening with `off`, the denial line without the path.
- [x] 3.3 `AdminIpAllowlistAuditTest` (database): default writes nothing, on, reorder, change, off, concurrent starts with the same and with different states, the revision in `reason`, a slow first connection, unreachable database, running as `admin_app`.
- [x] 3.4 `CsamWebhookRoutesTest` (database): a cookie request from a refused address (valid and unknown session), from an allowed address, and a Worker request with the allowlist on. `AdminIpAllowlistTest`: no other file outside the admin module looks up an admin session.
- [x] 3.5 `AdminCacheControlTest`: add `AdminIpAllowlist.kt` to the reviewed `Cache-Control` writers.

## 4. Docs

- [x] 4.1 `docs/07`: replace the Layer 2 bullet with the shipped control and add the runbook (create the slot, turn on, break-glass with `--to-latest`, who changed it, the preconditions and lockout causes). In the origin-secret runbook, correct the "only shows as spurious 429s" note and add the allowlist step to rotation and rollback.
- [x] 4.2 `docs/05`: the slot list, the `call.clientIp` consumers and the Pseudo IPv4 warning in § Client IP Extraction. `docs/04` slot list; `docs/06` the CSAM webhook's admin path; `docs/10` production slot checklist.

## 5. Verification

- [x] 5.1 Local gate, CI-equivalent, on fresh containers.
- [x] 5.2 Local end-to-end run: off, on and refused, on and allowed, break-glass, and the audit-log rows, with before/after evidence. Evidence shows documentation or loopback addresses only.
- [x] 5.3 Four-lens review; apply the findings.
- [x] 5.4 Operator, before any deploy maps the slot: create it with version 1 = `192.0.2.0/24` and version 2 = `off`, and grant the runtime service account access. The orchestrator relays the commands.
- [x] 5.5 Staging: deploy the branch and confirm that the panel is unchanged with the allowlist off. After the first cold start, the log has `event=admin_ip_allowlist state=off` and no `event=admin_ip_allowlist_audit_failed` (the recording may be the admin pool's first connection, with a 1.5 s limit).
- [x] 5.6 Staging, with operator approval: a tagged `--no-traffic` revision bound to slot version 1 answers `403` while the live revision stays off. The approval request names the two audit rows this writes.
- [x] 5.7 Clean up 5.6 (design § Migration Plan step 4): bind `latest` again, move the tag to the clean revision and check it, `update-traffic --to-latest`, check the serving revision, remove the tag, disable the slot version that holds the test range (identified by its value).
- [x] 5.8 From 5.7: the runbook unpins the service before it creates the new revision, with a test that pins the order.
