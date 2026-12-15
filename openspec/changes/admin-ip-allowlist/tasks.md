## 0. Preflight

- [x] 0.1 Reconcile with the canonical docs: `docs/07` § Security Layer 2 is the only source; `docs/08` Open Decision #13 (IAP) is unchanged; the admin mockup board has no frame for an allowlist (frame 14 shows WebAuthn keys and sessions only).
- [ ] 0.2 Operator decision relayed by the orchestrator: configuration in a Secret Manager slot (recommended) or in the panel.

## 1. Allowlist

- [ ] 1.1 Add `admin/auth/AdminIpAllowlist.kt`: parse the slot value (off rules, commas, skipped entries logged by position), range matching for IPv4 and IPv6, canonical ranges, and the startup line.
- [ ] 1.2 Add the route-scoped guard plugin: `403`, fixed plain-text body, `Cache-Control: no-store`, WARN line with the client address.
- [ ] 1.3 `AdminAuditLogger`: the `admin_ip_allowlist_changed` action type and its transactional writer, attributed to the system actor.
- [ ] 1.4 Add the startup recording: advisory lock, read the newest row, insert when the state differs, fail-soft with an ERROR line.

## 2. Wiring

- [ ] 2.1 `AdminModule.kt`: a required `ipAllowlist` parameter; install the guard on `route("/admin")` when it is on.
- [ ] 2.2 `Application.kt`: resolve the bare slot, pass it to `admin(...)`, run the recording in the background on the admin pool.
- [ ] 2.3 `deploy-staging.yml`: map `ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest`.
- [ ] 2.4 `withAdminApp` and `AdminCsrfMiddlewareTest`: pass an allowlist (off by default).

## 3. Tests

- [ ] 3.1 `AdminIpAllowlistTest` (no database): the off values, IPv4 and IPv6 boundaries, bare addresses, host bits, zero prefix, IPv4-mapped clients, malformed entries and their log lines, the startup line, and the wiring and deploy pins.
- [ ] 3.2 `AdminIpAllowlistGuardTest` (database): every registered admin route refused, session untouched, login spends no throttle budget and writes no row, allowed address, normalised paths, `unknown` address, spoofed headers, routes outside `/admin`, all-malformed value, reopening with `off`, the denial line.
- [ ] 3.3 `AdminIpAllowlistAuditTest` (database): default writes nothing, on, reorder, change, off, concurrent starts, unreachable database, running as `admin_app`.
- [ ] 3.4 `AdminCacheControlTest`: add `AdminIpAllowlist.kt` to the reviewed `Cache-Control` writers.

## 4. Docs

- [ ] 4.1 `docs/07`: replace the Layer 2 bullet with the shipped control and add the runbook (create the slot, turn on, break-glass, who changed it, origin-secret precondition).
- [ ] 4.2 `docs/05` and `docs/04` slot lists; `docs/10` production slot checklist.

## 5. Verification

- [ ] 5.1 Local gate, CI-equivalent, on fresh containers.
- [ ] 5.2 Local end-to-end run: off, on and refused, on and allowed, break-glass, and the audit-log rows, with before/after evidence.
- [ ] 5.3 Four-lens review; apply the findings.
- [ ] 5.4 Operator: create the staging slot holding `off` and grant the runtime service account access. The orchestrator relays the commands.
- [ ] 5.5 Staging: deploy the branch and confirm that the panel is unchanged with the allowlist off.
- [ ] 5.6 Staging, with operator approval: a tagged revision with 0 % traffic and the allowlist on answers `403`; the live revision stays off; remove the tag afterwards.
