## Context

- `/admin/*` is served by the single Cloud Run service behind Cloudflare. IAP and the load balancer are Bucket 2 (production billing) and not available on staging.
- `ClientIpExtractor` already resolves the real client address into `call.clientIp`: `CF-Connecting-IP` only behind the origin-secret gate, else the hop Google's front end appends.
- The repository is public, so an operator's address ranges must not appear in the workflow file or in an Actions log.
- The deploy uses `--set-env-vars` and `--set-secrets`, which replace the service's whole environment. A value set by hand with `gcloud run services update` is lost at the next deploy.
- The operator is behind CGNAT. A single fixed home address is not something they can allowlist; a VPN exit address or a provider range is.

## Goals / Non-Goals

**Goals:**
- Default off, with no observable difference from today.
- When on, refuse a non-allowlisted address before any admin code runs, on every current and future admin route.
- A way back that depends on neither the operator's address, nor an admin session, nor the database.
- Every change visible in the panel's audit log.

**Non-Goals:**
- Replacing IAP as the primary network layer (`docs/08` Open Decision #13 stands).
- A management UI.
- Per-admin or per-role ranges.
- Allowlisting `/internal/*` (OIDC-gated) or the public API.

## Decisions

### D1. Configuration lives in a Secret Manager slot bound at deploy

`SecretResolver.resolve("admin-ip-allowlist")` (env `ADMIN_IP_ALLOWLIST`), the same convention as `cloudflare-origin-secret`. The ranges are not a credential, but they are operator network data, and this repository and its workflow logs are public.

Alternatives:
- **Plain `--set-env-vars`, like `INTERNAL_OIDC_ALLOWED_PRINCIPALS`.** Publishes the operator's ranges in git and in the workflow log.
- **Firebase Remote Config, edited on the Feature Flags page.** Puts the editor behind the lock it controls: a wrong save locks the panel, an owner session taken over from an allowed address could widen the list, and every admin request would depend on a Remote Config read with a fail-open or fail-closed choice when it is down.
- **A database table with its own page.** The same lockout problem, plus a migration, grants and a page the mockup board does not have.

### D2. Off means "no entries", and the guard is then not installed

The value is off when it is missing, when it is `off` (any case), or when it holds no entry at all after splitting on commas and trimming. The last case includes a lone comma, which the neighbouring Cloudflare runbook uses as its "unset" value. When off, the plugin is not installed, so "no behaviour change" is structural.

The allowlist is on as soon as the value holds one non-empty entry.

### D3. A malformed entry is skipped, not fatal

Cloud Run resolves a `:latest` secret at instance start. A boot failure on a bad value would take down the whole API at the next cold start, with no deploy in progress to stop it. Skipping the entry keeps the blast radius inside the panel, and a skipped entry can only narrow access. If nothing valid remains, the panel denies everyone and the break-glass applies.

The ERROR line reaches Sentry. It names the entry's position, never its text: a slot pasted with the wrong content could hold a credential.

### D4. A route-scoped plugin on `route("/admin")`

`createRouteScopedPlugin` with `on(CallSetup)`, the `InternalEndpointAuth` pattern. The plugin sits on the parent node, so it covers the ungated routes (login, enrollment, static, the bare redirect), the `authenticate` subtree and any route another change adds. Route-level installation also covers router-normalised paths (`//admin/users`, `/%61dmin/login`) that a raw path-prefix check would miss.

An unmapped path (`/admin/nonexistent-page`) has no route node and still answers the routing layer's `404`. It discloses nothing.

### D5. The refusal is `403`, plain text, `no-store`

`403` rather than `404`: the panel's existence is already public through the login page whenever the control is off, and an operator who hits it needs to recognise it. The body is one fixed sentence with no address and no configuration detail.

`no-store` matters because Cloudflare caches by file extension. Without it, a refusal for `/admin/static/admin.css` could be cached at the edge and served to an allowed admin.

### D6. Matching on the standard library

`InetAddress` parses a literal that `InetSanitizer.isInetLiteral` has already accepted, so no DNS lookup happens. A range is stored as its network bits; a match compares the address family and those bits. Host bits in an entry are ignored (`203.0.113.7/24` means `203.0.113.0/24`). An IPv4-mapped IPv6 client address (`::ffff:a.b.c.d`) is matched as its IPv4 address, which is how the JDK parses it.

A client address that is not an IP literal (the extractor's `unknown` last resort) matches nothing and is refused.

### D7. Audit by comparing at startup

The process cannot observe a slot edit, only the value it starts with. At startup, in the background, the app takes a transaction-scoped advisory lock, reads the newest `admin_ip_allowlist_changed` row, and inserts a new row when the active state differs. No earlier row counts as off, so an environment that never turns the control on never writes a row. The lock stops two instances that start together from recording the same change twice.

The row uses the V18 system actor, with `before_state` and `after_state` holding `enabled`, the canonical `ranges` and, when present, the count of skipped entries. The ranges are the same class of data as the `ip` column that every admin role already sees, so the viewer's owner/admin state mask is not extended.

A failure to write is logged at ERROR and does not affect enforcement or startup. The next start retries, because the last recorded state still differs.

Who changed the slot is in GCP Cloud Audit Logs (Admin Activity, always on). The runbook gives the query.

### Standards conformance

- **Layers (docs/12):** backend admin module only. The operator surface is the Secret Manager slot plus the runbook. There is no mobile layer and no wire contract. No layer is deferred.
- **Pattern Registry (docs/11):** builds on existing patterns only: `SecretResolver` slots, a route-scoped plugin like `InternalEndpointAuth`, `call.clientIp`, `AdminAuditLogger` for the row. No new dependency.

## Risks / Trade-offs

- **[The operator locks the panel]** → Break-glass: add an `off` version and roll a revision. Both commands need only GCP access and are in the runbook.
- **[CGNAT rotates the operator out of range mid-session]** → Allowlist a VPN exit address or a provider range, not the current address. The default stays off.
- **[The origin-secret gate is unset]** → `CF-Connecting-IP` is then spoofable and the allowlist can be bypassed. `event=client_ip_origin_secret_unset` already fires at ERROR on staging and production. The runbook makes a set origin secret a precondition for turning the control on.
- **[Two revisions with different values run side by side]** → Each start records the state it sees, so the audit log can alternate between them. The rows are true; a tagged test revision should be removed when the test ends.
- **[A scanner floods the panel while the control is on]** → One WARN line per refused request, the same shape and ceiling as the login-throttle line.

## Migration Plan

1. The operator creates `staging-admin-ip-allowlist` holding `off` and grants the runtime service account access.
2. Deploy. The startup line reads `event=admin_ip_allowlist state=off`, and the panel behaves as before.
3. Demonstrate the control on a tagged revision with 0 % traffic. The live revision stays off throughout.

Rollback: revert the commit. The slot can stay; nothing reads it.

## Open Questions

None.
