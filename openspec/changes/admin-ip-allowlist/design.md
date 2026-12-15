## Context

- `/admin/*` is served by the single Cloud Run service behind Cloudflare. IAP and the load balancer are Bucket 2 (production billing) and not available on staging.
- `ClientIpExtractor` already resolves the real client address into `call.clientIp`: `CF-Connecting-IP` only behind the origin-secret gate, else the hop Google's front end appends.
- The repository is public, so an operator's address ranges must not appear in the workflow file or in an Actions log.
- The deploy uses `--set-env-vars` and `--set-secrets`, which replace the service's whole environment. A value set by hand with `gcloud run services update` is lost at the next deploy.
- Admin networks are often CGNAT, so a home address is not a stable thing to allowlist; a VPN exit address is.

## Goals / Non-Goals

**Goals:**
- Default off, with no observable difference from today.
- When on, refuse a non-allowlisted address before any admin code runs, on every current and future admin route.
- A way back that depends on neither the operator's address, nor an admin session, nor a database write.
- Every change visible in the panel's audit log.

**Non-Goals:**
- Replacing IAP as the primary network layer (`docs/08` Open Decision #13 stands).
- A management UI.
- Per-admin or per-role ranges.
- Allowlisting the public API or the machine callers of `/internal/*` (the OIDC workers, the vendor webhooks, the CSAM webhook's Worker path).

## Decisions

### D1. Configuration lives in a Secret Manager slot bound at deploy

`SecretResolver.resolve("admin-ip-allowlist")` (env `ADMIN_IP_ALLOWLIST`), the same convention as `cloudflare-origin-secret`. The ranges are not a credential, but they are operator network data, and this repository and its workflow logs are public.

Cloud Run resolves an environment variable bound to `:latest` when an instance starts ([docs](https://docs.cloud.google.com/run/docs/configuring/services/secrets)). With `min-instances=0`, a new slot version therefore takes effect at the next cold start, without a deploy. The runbook says so, and the staging demonstration is built around it (§ Migration Plan).

Alternatives:
- **Plain `--set-env-vars`, like `INTERNAL_OIDC_ALLOWED_PRINCIPALS`.** Publishes the operator's ranges in git and in the workflow log.
- **Firebase Remote Config, edited on the Feature Flags page.** Puts the editor behind the lock it controls: a wrong save locks the panel, an owner session taken over from an allowed address could widen the list, and every admin request would depend on a Remote Config read with a fail-open or fail-closed choice when it is down.
- **A database table with its own page.** The same lockout problem, plus a migration, grants and a page the mockup board does not have.

### D2. Off means "no entries", and the guard is then not installed

The value is off when it is missing, when it is `off` (any case), or when it holds no entry at all after splitting on commas and trimming. The last case includes a lone comma, which the neighbouring Cloudflare runbook uses as its "unset" value. When off, the plugin is not installed, so "no behaviour change" under `/admin` is structural. The CSAM webhook asks the allowlist on its cookie path either way, and an allowlist that is off admits everyone.

The allowlist is on as soon as the value holds one non-empty entry.

An unset variable also means off, but on staging and production the deploy binds the slot, so an unset variable there means the binding was lost. If the control had been on, the panel would reopen silently. The startup line is therefore ERROR in that case, like the origin secret's `alertIfUnset`. An explicit `off` is quiet.

### D3. A malformed entry is skipped, not fatal

Cloud Run resolves a `:latest` secret at instance start. A boot failure on a bad value would take down the whole API at the next cold start, with no deploy in progress to stop it. Skipping the entry keeps the blast radius inside the panel, and a skipped entry can only narrow access.

**A value with entries but none valid means on with an empty list: everyone gets `403`.** The operator asked for a restriction and mistyped it. Treating that as off would open the panel exactly when someone believes it is closed, with no visible sign. A closed panel is noticed at the first visit, the ERROR line names the cause, and the break-glass reopens it.

The ERROR line reaches Sentry. It names the entry's position, never its text: a slot pasted with the wrong content could hold a credential.

The prefix must be one to three ASCII digits before conversion: `toInt` also accepts `-0` and `+24`, and `203.0.113.7/-0` would open all of IPv4. An IPv4-mapped IPv6 entry (`::ffff:203.0.113.0/120`) is malformed, because the JDK turns it into a 4-byte address and the prefix no longer means what was written.

### D4. A route-scoped plugin on `route("/admin")`

`createRouteScopedPlugin` with `on(CallSetup)`, the `InternalEndpointAuth` pattern. The plugin sits on the parent node, so it covers the ungated routes (login, enrollment, static, the bare redirect), the `authenticate` subtree and any route another change adds. Route-level installation also covers router-normalised paths (`//admin/users`, `/%61dmin/login`) that a raw path-prefix check would miss.

Three answers never reach the guard, and all three are accepted:
- A path or method with no matching route keeps the routing layer's `404` or `405`. No admin code runs. It shows which fixed admin paths exist, which this public repository shows anyway.
- An oversize body gets `413` from the application-wide body limit, which runs before routing.
- Cloudflare may serve a cached `/admin/static/*` asset without asking the origin. The assets are public files.

**The one admin path outside the subtree.** `POST /internal/csam-webhook` runs its own admin-session check when the request carries the admin cookie, because it must sit outside both `/admin` and the OIDC gate. It can ban an account and remove its posts, so leaving it out would leave a destructive admin action reachable from any address with a stolen cookie. The handler therefore calls the allowlist itself, in the cookie branch, before the session lookup. A plugin on the route would be wrong: it would also refuse the Cloudflare Worker, whose address is Cloudflare's, and a takedown must not depend on the admin network. The panel's own takedown form runs in-process from `/admin/csam/takedown`, so the guard already covers it.

A source scan in the tests fails when any other file outside the admin module looks up an admin session, so the next such path is a reviewed decision.

### D5. The refusal is `403`, plain text, `no-store`

`403` rather than `404`: the panel's existence is already public through the login page whenever the control is off, and an operator who hits it needs to recognise it. The body is one fixed sentence with no address and no configuration detail.

The CSAM webhook answers JSON, so its refusal uses that route's own `forbidden` envelope. Its `403` carries no `no-store`: a `POST` response is not cached.

The denial line logs the client address and nothing else from the request. `/admin/enroll/{token}` carries a live credential in its path, and a refusal does not consume it.

`no-store` matters because Cloudflare caches by file extension. Without it, a refusal for `/admin/static/admin.css` could be cached at the edge and served to an allowed admin.

### D6. Matching on the standard library

`InetAddress` parses a literal that `InetSanitizer.isInetLiteral` has already accepted, so no DNS lookup happens. A range is stored as its network bits; a match compares the address family and those bits. Host bits in an entry are ignored (`203.0.113.7/24` means `203.0.113.0/24`). An IPv4-mapped IPv6 client address (`::ffff:a.b.c.d`) is matched as its IPv4 address, which is how the JDK parses it.

A client address that is not an IP literal (the extractor's `unknown` last resort) matches nothing and is refused.

### D7. Audit by comparing at startup

The process cannot observe a slot edit, only the value it starts with. At startup, in the background, the app takes a transaction-scoped advisory lock, reads the newest `admin_ip_allowlist_changed` row, and inserts a new row when the active state differs. No earlier row counts as off, so an environment that never turns the control on never writes a row.

- **Two instances starting together.** The lock serialises compare-and-insert, so the second one sees the first one's row and writes nothing. The lock and the read are separate statements, so the read's snapshot starts after the lock is held. The insert sets `created_at` to `clock_timestamp()`: the column default is the transaction's start, which can precede the wait for the lock and would put rows out of order. The lock key is a constant outside the 32-bit range, away from the `hashtext` keys other features use.
- **Two live revisions with different values.** During a rollout, or with a tagged test revision, each cold start may find the other revision's state and record its own, so rows can alternate. This is accepted: each row is true (that revision enforces that list), Cloud Run does not tell an instance whether its revision serves traffic, and suppressing rows could hide a real change. The `reason` column holds the Cloud Run revision name, so a reader can tell the two apart.

The row is a direct insert in the same file, like the scheduled workers' audit rows, so `AdminAuditLogger` is unchanged. It uses the V18 system actor, with `before_state` and `after_state` holding `enabled`, the canonical `ranges` and, when present, the count of skipped entries. The ranges are the same class of data as the `ip` column that every admin role already sees, so the viewer's owner/admin state mask is not extended.

The recording may be the first use of the admin pool, whose connection timeout is 1.5 s, so it is tried three times. If all fail, it is logged at ERROR and does not affect enforcement or startup. The next start tries again, because the last recorded state still differs; a list that was changed back before then leaves no row, only the ERROR line and the slot's Cloud Audit Logs.

Who changed the slot is in GCP Cloud Audit Logs, not in the panel. `AddSecretVersion` is an `ADMIN_WRITE` method ([Secret Manager audit logging](https://docs.cloud.google.com/secret-manager/docs/audit-logging)), so it goes to the Admin Activity log. That log is always written and cannot be disabled ([Cloud Audit Logs overview](https://docs.cloud.google.com/logging/docs/audit)), and its retention is fixed at 400 days ([quotas](https://docs.cloud.google.com/logging/quotas)). Verified 2026-12-15. The runbook gives the query.

The recording is skipped when `KTOR_ENV=test`, like the neighbouring boot-time prime: suites that boot the full module would otherwise write rows into a shared test database. The recorder is tested directly.

### Standards conformance

- **Layers (docs/12):** backend admin module only. The operator surface is the Secret Manager slot plus the runbook. There is no mobile layer and no wire contract. No layer is deferred.
- **Pattern Registry (docs/11):** builds on existing patterns only: `SecretResolver` slots, a route-scoped plugin like `InternalEndpointAuth`, `call.clientIp`, and the scheduled workers' system-actor audit insert. No new dependency.

## Risks / Trade-offs

- **[The operator locks the panel]** → Break-glass: add an `off` version, unpin the service with `--to-latest`, and force a new revision bound to `latest`. The commands need only GCP access and are in the runbook. The binding matters while the staging demonstration has the variable on version 1. The unpinning matters when an earlier `--no-traffic` deploy has pinned the service to a named revision. It comes first because Cloud Run retires a new revision of a pinned service without starting it, and `--to-latest` picks the latest *ready* revision (seen in the staging demonstration).
- **[CGNAT rotates the operator out of range mid-session]** → Allowlist a VPN exit address or a provider range, not the current address. The default stays off.
- **[The origin-secret gate is unset]** → `CF-Connecting-IP` is then spoofable and the allowlist can be bypassed. `event=client_ip_origin_secret_unset` already fires at ERROR on staging and production. The runbook makes a set origin secret a precondition for turning the control on.
- **[The origin secret and the Cloudflare rule disagree]** → `call.clientIp` becomes a Cloudflare edge address and everyone is refused. The denial line shows the edge address. The origin-secret runbook gains a step: turn the allowlist off before a rotation or a rollback. Cloudflare ranges must never be allowlisted.
- **[A dual-stack client is allowlisted on one family only]** → The browser may connect over the other one and be refused. The runbook says to list both families.
- **[Two revisions with different values run side by side]** → Alternating audit rows, accepted in D7. A tagged test revision is removed when the test ends.
- **[A tagged revision keeps serving `/admin` with its own list]** → The deploy workflow creates no tags. The runbook checks for leftover ones before the control is turned on.
- **[A scanner floods the panel while the control is on]** → One WARN line per refused request, the same shape and ceiling as the login-throttle line.

## Migration Plan

1. Before any deploy maps the slot, the operator creates `staging-admin-ip-allowlist` with version 1 = `192.0.2.0/24` (a documentation range that no client has), adds version 2 = `off`, and grants the runtime service account access. `latest` is `off` from the first deploy on, so no cold start can turn the live panel's control on.
2. Deploy. The startup line reads `event=admin_ip_allowlist state=off`, and the panel behaves as before.
3. Demonstrate the control, with the operator's approval:
   - deploy a tagged revision with `--no-traffic` whose variable is bound to version **1**, and request the tag URL: `403`;
   - the live revision stays bound to `latest` (`off`) and serves throughout;
   - the tagged revision shares the staging database, so it writes one audit row, and the next cold start of the live revision writes one more. They cannot be deleted.
4. Clean up, because `--no-traffic` pins the service to a named revision and later deploys would serve nobody:
   - bind the variable to `latest` again, which creates a clean revision. Cloud Run retires it without starting it, so the demonstration revision is still the latest ready one;
   - move the tag to the clean revision, which starts it without live traffic, and check that it is the latest ready one and answers `200` on the login page;
   - `update-traffic --to-latest` and remove the tag, then check the live login page;
   - disable the slot version that holds the test range. Identify it by its value, not its number: disabling the latest version stops new instances of the whole API from starting.

Rollback: revert the commit. The slot can stay; nothing reads it.

## Open Questions

None.
