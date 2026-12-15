## Why

`docs/07-Operations.md` § Security, Layer 2 lists "IP allowlist (VPN static IP for travel)" among the admin panel's application-level controls. It is the only Layer 2 bullet with no implementation and no spec. Until IAP lands with the production load balancer (`docs/08` Open Decision #13), `/admin/*` is reachable from any address, and the login page is the first thing an attacker meets.

An admin's network is often CGNAT, where the egress address can change from one connection to the next. So the control has to ship **off**, and turning it on must never be able to lock the operator out for good.

## What Changes

- **A network allowlist in front of the whole `/admin` subtree.** When it is on, a request whose `call.clientIp` is outside the configured IPv4/IPv6 ranges gets `403` before any admin code runs: no login form, no Argon2id work, no session lookup, no login-throttle budget spent. It covers the login, enrollment, logout and static-asset routes, and any admin route added later.
- **The same check on the one admin path outside `/admin`.** `POST /internal/csam-webhook` also accepts the admin session cookie, for a destructive action. That path is refused in the same way. The route's other path, the Cloudflare Worker with its Bearer token and HMAC signature, is never checked against the allowlist.
- **Configured by one Secret Manager slot, `admin-ip-allowlist`.** The value is `off`, or a comma-separated list of addresses and CIDR ranges. A missing, blank or `off` value means off. Off is the default and leaves every response as it is today.
- **Break-glass without the panel, a database write or a fixed address.** Adding a slot version that holds `off` and rolling a revision turns the control off. It needs only GCP access.
- **A malformed entry never widens access and never stops the API.** It is skipped and logged at ERROR. If a value has entries but none is valid, the control is on with an empty list: the panel denies everyone while the rest of the API keeps serving.
- **Every allowlist change is audit-logged.** At startup the app compares the active allowlist with the last recorded one. If they differ, it writes one `admin_actions_log` row attributed to the system actor, with the ranges before and after and the revision that recorded them. Who made the change is recorded by GCP Cloud Audit Logs.
- **Denials are logged** as `event=admin_ip_allowlist_denied` with the client address, so the operator can see which address was refused.

No management UI: the admin mockup board has no frame for it, and an allowlist that can be edited from the panel it protects can lock its own editor out.

## Capabilities

### New Capabilities

- `admin-ip-allowlist`: the opt-in network allowlist for `/admin/*` and for admin sessions used outside it, its configuration format, its break-glass, and its audit trail.

### Modified Capabilities

- `admin-panel-scaffold`: the "Authenticated admin responses are never stored by the browser" requirement names the allowlist guard as the fourth place in the admin module that may set `Cache-Control`. Its `403` carries `no-store`, so the CDN cannot cache a refusal for a static asset and serve it to an allowed admin.
- `internal-endpoint-auth`: the "`/internal/csam-webhook` provides its own non-OIDC auth on two paths" requirement says that the allowlist applies to the admin-session path and never to the Worker path.

## Impact

- **Code:**
  - new `admin/auth/AdminIpAllowlist.kt`: parsing, range matching, the route-scoped guard plugin and the startup audit;
  - `admin/AdminModule.kt`: one parameter and one `install` on the `/admin` route;
  - `moderation/csam/CsamWebhookRoutes.kt`: one parameter, and the check in front of the admin-session path;
  - `Application.kt`: resolves the slot, passes the allowlist to both and starts the audit.
- **Database:** none. No migration and no new grant: `admin_app` already holds `SELECT` and `INSERT` on `admin_actions_log`.
- **Deploy:** `deploy-staging.yml` maps `ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest`.
- **Operator step (staging, before merge):** create the `staging-admin-ip-allowlist` slot, with `off` as its latest version, and grant the runtime service account access. `--set-secrets` against a missing slot fails the deploy.
- **Invariants:** the client address comes from `call.clientIp` only. The control is therefore as strong as the Cloudflare origin-secret gate (#530): with that slot unset, `CF-Connecting-IP` can be spoofed, and with a slot that does not match the Cloudflare rule, every client looks like a Cloudflare edge address and is refused.
- **Docs:** `docs/06` (the CSAM webhook's admin path), `docs/07` (Layer 2 bullet, the runbook, and the origin-secret runbook's rotation and rollback notes), `docs/05` (slot list and § Client IP Extraction), `docs/04` (slot list), `docs/10` (production slot checklist).
