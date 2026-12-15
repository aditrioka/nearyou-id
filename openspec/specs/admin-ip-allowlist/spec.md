# admin-ip-allowlist Specification

## Purpose
An opt-in network allowlist for the admin panel. When it is on, a request from an address outside the configured IPv4 and IPv6 ranges is refused before any admin code runs. It covers every `/admin` route and the admin-session path of `/internal/csam-webhook`. It is off by default, because an admin's own address can change at any time behind CGNAT. One Secret Manager slot configures it, so it can be turned off without the panel it protects, and every change is recorded in the admin audit log.

## Requirements
### Requirement: The admin IP allowlist is off unless the slot holds an entry

The system SHALL read the admin IP allowlist once, at startup, from `SecretResolver.resolve("admin-ip-allowlist")` (env `ADMIN_IP_ALLOWLIST`; staging slot `staging-admin-ip-allowlist`, production slot `admin-ip-allowlist`). The value SHALL be split on commas and each entry trimmed; empty entries SHALL be dropped.

The allowlist SHALL be **off** when:
- the value is unset;
- the trimmed value equals `off`, ignoring case; or
- no entry remains after splitting (a blank value, or commas only).

Otherwise it SHALL be **on**.

While the allowlist is off, every `/admin` response SHALL be the same as without this capability, whatever the client address.

At startup the system SHALL log `event=admin_ip_allowlist` with the state (`on` or `off`) and, when on, the number of active ranges and of skipped entries. When `ktor.environment` is `staging` or `production` and the value is unset or blank, that line SHALL be ERROR with `reason=unset`, because the deploy binds the slot there. In every other case it SHALL be INFO.

`Application.module()` SHALL pass the resolved allowlist to `admin(...)`, and `admin(...)` SHALL require it as an explicit argument, so wiring that forgets it does not compile.

#### Scenario: Unset, blank, separator-only and off values leave the panel open
- **GIVEN** the slot resolves to null, `""`, `"  "`, `","`, `"off"`, `" OFF\n"`
- **WHEN** a client at any address sends `GET /admin/login`
- **THEN** the response SHALL be `200` with the login form for each value

#### Scenario: A lost slot binding is reported on staging and production
- **GIVEN** the value is unset
- **WHEN** the application starts with `ktor.environment` `staging` or `production`
- **THEN** the startup line SHALL be ERROR with `state=off` and `reason=unset`
- **AND** with any other environment, or with the value `off`, it SHALL be INFO

#### Scenario: One entry turns the allowlist on
- **GIVEN** the slot resolves to `203.0.113.0/24`
- **WHEN** the application starts
- **THEN** the allowlist SHALL be on AND the startup line SHALL report one active range and zero skipped entries

#### Scenario: The application wires the bare slot and the staging deploy binds it
- **WHEN** `Application.kt` and `.github/workflows/deploy-staging.yml` are read
- **THEN** `admin(...)` SHALL receive the allowlist parsed from `resolve("admin-ip-allowlist")` (the bare slot, never `secretKey(...)` output)
- **AND** the service deploy's `--set-secrets` SHALL map `ADMIN_IP_ALLOWLIST=staging-admin-ip-allowlist:latest`

### Requirement: Entries are IPv4 or IPv6 addresses and CIDR ranges

An entry SHALL be an IPv4 or IPv6 literal, optionally followed by `/` and a prefix length of one to three ASCII digits. The prefix SHALL be 0 to 32 for IPv4 and 0 to 128 for IPv6. An IPv4-mapped IPv6 literal (`::ffff:a.b.c.d`, or its hexadecimal form) SHALL be malformed as an entry: an IPv4 range is written in IPv4 form. An entry without a prefix SHALL match that one address. Host bits in an entry SHALL be ignored.

A client address SHALL match an entry only when both are of the same address family and the client's leading prefix bits equal the entry's. An IPv4-mapped IPv6 client address (`::ffff:a.b.c.d`) SHALL be matched as `a.b.c.d`.

Parsing and matching SHALL NOT perform a DNS lookup. An entry that is not an IP literal, such as a host name, SHALL be malformed.

A malformed entry SHALL be skipped. The system SHALL log `event=admin_ip_allowlist_invalid_entry` at ERROR with the entry's position in the list and SHALL NOT log its text. Skipping SHALL NOT stop the application from starting, and SHALL NOT turn the allowlist off: when every entry is malformed, the allowlist is on and matches no address.

#### Scenario: IPv4 range boundaries
- **GIVEN** the entry `203.0.113.64/26`
- **THEN** `203.0.113.64` and `203.0.113.127` SHALL match
- **AND** `203.0.113.63` and `203.0.113.128` SHALL NOT match

#### Scenario: A prefix that is not on an octet boundary
- **GIVEN** the entry `10.20.0.0/14`
- **THEN** `10.23.255.255` SHALL match AND `10.24.0.0` SHALL NOT match

#### Scenario: IPv6 range boundaries
- **GIVEN** the entry `2001:db8:1:2::/64`
- **THEN** `2001:db8:1:2::1` and `2001:0DB8:1:2:ffff:ffff:ffff:ffff` SHALL match
- **AND** `2001:db8:1:3::1` SHALL NOT match

#### Scenario: A bare address matches only itself
- **GIVEN** the entries `198.51.100.7` and `2001:db8::7`
- **THEN** `198.51.100.7` and `2001:db8:0:0:0:0:0:7` SHALL match
- **AND** `198.51.100.8` and `2001:db8::8` SHALL NOT match

#### Scenario: Host bits are ignored
- **GIVEN** the entry `203.0.113.7/24`
- **THEN** `203.0.113.200` SHALL match

#### Scenario: A zero prefix matches its own family only
- **GIVEN** the entry `0.0.0.0/0`
- **THEN** any IPv4 address SHALL match AND no IPv6 address SHALL match

#### Scenario: An IPv4-mapped client address matches the IPv4 range
- **GIVEN** the entry `203.0.113.0/24`
- **THEN** `::ffff:203.0.113.9` SHALL match

#### Scenario: Malformed entries are skipped and reported without their text
- **GIVEN** the value `203.0.113.0/24` followed by `admin.example.test`, `198.51.100.0/33`, `2001:db8::/129`, `198.51.100.0/`, `198.51.100.0/-1`, `198.51.100.0/-0`, `198.51.100.0/+24`, `198.51.100.0/99999999999`, `203.0.113.0/24/8`, `::ffff:198.51.100.0/120`, `::ffff:c633:6400`
- **WHEN** the application starts
- **THEN** it SHALL start, with one active range and eleven skipped entries
- **AND** eleven ERROR lines `event=admin_ip_allowlist_invalid_entry` SHALL name positions 2 to 12
- **AND** no address outside `203.0.113.0/24` SHALL match
- **AND** no log line SHALL contain the text of a skipped entry

#### Scenario: A value with no valid entry denies everyone and keeps the API up
- **GIVEN** the value `not-an-address`
- **WHEN** a client sends `GET /admin/login`
- **THEN** the response SHALL be `403`
- **AND** a route outside `/admin` that does not authenticate an admin session SHALL answer as usual

### Requirement: While on, the allowlist refuses other addresses before any admin code runs

While the allowlist is on, the system SHALL answer `403 Forbidden` to every request that resolves to a route under `/admin` and whose `call.clientIp` matches no entry. A `call.clientIp` that is not an IP literal SHALL be refused.

The check SHALL cover the whole `/admin` route subtree, including routes outside the session gate (`GET /admin`, the login, the enrollment link, the static assets) and routes that other capabilities add later. It SHALL run before the session gate, the CSRF gate, the login throttle and every handler, so a refused request SHALL NOT read or refresh a session, verify a credential, spend login-throttle budget or write an `admin_actions_log` row. It SHALL hold for router-normalised paths (`//admin/users`, `/%61dmin/login`).

The check SHALL take the address from `call.clientIp` only (`client-ip-extraction`). It SHALL NOT read `X-Forwarded-For` or `CF-Connecting-IP` itself.

The refusal SHALL have a fixed plain-text body that names neither the client address nor the configured ranges, SHALL carry `Cache-Control: no-store`, and SHALL carry the host-wide security headers (`admin-panel-scaffold`).

Each refusal SHALL log `event=admin_ip_allowlist_denied` at WARN with the client address. That line SHALL NOT carry the request path or query: the enrollment path holds a live credential.

Routes outside `/admin` SHALL NOT be affected, except the admin-session path of the CSAM webhook (next requirement). The guard sees only requests that match an admin route, so these answers stay as they are while the allowlist is on:
- the routing layer's `404` or `405` for an admin path or method with no route;
- the application-wide body limit's `413`;
- a static asset that the CDN serves from its cache.

#### Scenario: A refused address gets 403 on every registered admin route
- **GIVEN** the allowlist is on and does not contain the client's address
- **WHEN** the client requests every route registered under `/admin`, with a valid session cookie
- **THEN** each response SHALL be `403` with the fixed plain-text body, the five host-wide security headers, and exactly one `Cache-Control` header with the value `no-store`

#### Scenario: A refused request does not touch the session
- **GIVEN** the allowlist is on and does not contain the client's address, and a valid session
- **WHEN** the client sends `GET /admin/` with that session's cookie
- **THEN** the response SHALL be `403`
- **AND** the session's `last_active_at` SHALL be unchanged

#### Scenario: A refused login spends no throttle budget and writes no audit row
- **GIVEN** the allowlist is on and does not contain the client's address
- **WHEN** the client sends `POST /admin/login` with an existing admin's email and a wrong password
- **THEN** the response SHALL be `403`
- **AND** the login rate limiter SHALL NOT have been called AND no `admin_actions_log` row SHALL be written

#### Scenario: An allowed address uses the panel as before
- **GIVEN** the allowlist is on and contains the client's address
- **WHEN** the client sends `GET /admin/login`, and `GET /admin/` with a valid session
- **THEN** both responses SHALL be `200` with their usual content
- **AND** `GET /admin/` without a session SHALL redirect to `/admin/login`

#### Scenario: Router-normalised paths are refused too
- **GIVEN** the allowlist is on and does not contain the client's address
- **WHEN** the client sends `GET //admin/users` and `GET /%61dmin/login`
- **THEN** both responses SHALL be `403`

#### Scenario: An unresolvable client address is refused
- **GIVEN** the allowlist is on with the entries `0.0.0.0/0` and `::/0`
- **WHEN** a request whose `call.clientIp` is `unknown` reaches `GET /admin/login`
- **THEN** the response SHALL be `403`

#### Scenario: A spoofed forwarding header does not open the panel
- **GIVEN** the Cloudflare origin secret is set, and the allowlist contains `203.0.113.9` but not the client's address
- **WHEN** the client sends `GET /admin/login` with `CF-Connecting-IP: 203.0.113.9` and no valid `X-Origin-Verify`, or with `X-Forwarded-For: 203.0.113.9, <its own address>`
- **THEN** the response SHALL be `403`

#### Scenario: Routes outside /admin are unaffected
- **GIVEN** the allowlist is on and does not contain the client's address
- **WHEN** the client requests a route outside `/admin` that does not authenticate an admin session
- **THEN** the response SHALL be the same as with the allowlist off

#### Scenario: A refusal is logged with the client address and without the path
- **WHEN** `GET /admin/enroll/<token>?next=x` is refused
- **THEN** one WARN line `event=admin_ip_allowlist_denied` SHALL carry the client's address
- **AND** that line SHALL NOT contain the token, the path or the query

#### Scenario: Unmapped paths and methods keep the routing answer
- **GIVEN** the allowlist is on and does not contain the client's address
- **WHEN** the client sends `GET /admin/nonexistent-page` and `PUT /admin/login`
- **THEN** the responses SHALL be `404` and `405`, as with the allowlist off

### Requirement: The allowlist covers admin sessions used outside /admin

`POST /internal/csam-webhook` is mounted outside `/admin` and accepts the admin session cookie on one of its two paths (`internal-endpoint-auth`). While the allowlist is on, a request that carries that cookie and whose `call.clientIp` matches no entry SHALL be answered `403` with the route's own error envelope (code `forbidden`). The check SHALL run before the session lookup, so the answer does not depend on whether the session is valid, and SHALL log the same `event=admin_ip_allowlist_denied` line as a refusal under `/admin`.

The allowlist SHALL NOT apply to the Cloudflare Worker path of that route, which is a request without the cookie: its client address is Cloudflare's, and a takedown must never depend on the admin network.

`csamWebhookRoutes(...)` SHALL require the allowlist as an explicit argument. No other code outside the admin module SHALL authenticate an admin session without the same check.

#### Scenario: A cookie request from a refused address gets 403 and starts no takedown
- **GIVEN** the allowlist is on and does not contain the client's address
- **WHEN** the client sends `POST /internal/csam-webhook` with a valid owner session cookie and its CSRF token
- **THEN** the response SHALL be `403` AND no takedown SHALL run
- **AND** the response SHALL be `403`, not `401`, when the cookie names no session
- **AND** each refusal SHALL log one `event=admin_ip_allowlist_denied` line with the client address

#### Scenario: A cookie request from an allowed address works as before
- **GIVEN** the allowlist is on and contains the client's address
- **WHEN** the client sends `POST /internal/csam-webhook` with a valid owner session cookie and its CSRF token
- **THEN** the response SHALL be `200` AND the takedown SHALL run

#### Scenario: A Worker request passes while the allowlist is on
- **GIVEN** the allowlist is on and does not contain the Worker's address, or has no valid entry at all
- **WHEN** the Worker sends `POST /internal/csam-webhook` with a valid Bearer token and body signature and no admin cookie
- **THEN** the response SHALL be `200` AND the takedown SHALL run

#### Scenario: No unreviewed code authenticates an admin session outside the admin module
- **WHEN** the backend sources outside the admin module are scanned for the admin-session lookup
- **THEN** `CsamWebhookRoutes.kt` SHALL be the only file that calls it

### Requirement: Every allowlist change is recorded in the admin audit log

At startup the system SHALL compare the active allowlist state with the newest `admin_actions_log` row whose `action_type` is `admin_ip_allowlist_changed`. A missing row SHALL count as the off state. When the two differ, the system SHALL insert exactly one row with:
- `admin_id` = the `system` sentinel (`system-actor`);
- `action_type` = `admin_ip_allowlist_changed`;
- `before_state` = the previously recorded state and `after_state` = the active state;
- `reason` = `revision=<K_REVISION>` when Cloud Run sets that variable, else NULL;
- `target_type`, `target_id`, `ip` and `user_agent` NULL.

The revision SHALL NOT take part in the comparison, so a deploy that keeps the same allowlist writes no row.

A state SHALL hold `enabled` and, when enabled, `ranges`: the active entries in canonical form, without duplicates and in a stable order, so reordering the slot's entries is not a change. It SHALL also hold `invalid_entries`, the number of skipped entries, when that number is not zero. It SHALL NOT hold the text of a skipped entry.

The comparison and the insert SHALL be serialised across instances by a transaction-scoped advisory lock, so instances that start together with the same state record one change once. `created_at` SHALL be taken after the lock is held, so the newest row by `created_at` is always the last one recorded.

When revisions with different allowlists run side by side on one database, each start that finds another revision's state SHALL record its own. Alternating rows are expected then, and `reason` tells the revisions apart.

The recording SHALL NOT delay startup, and SHALL NOT run when `ktor.environment` is `test`. It SHALL be tried up to three times per start, because it can be the first use of the admin database pool. If every try fails, the system SHALL log `event=admin_ip_allowlist_audit_failed` once at ERROR, and the allowlist SHALL stay enforced.

#### Scenario: The default state writes nothing
- **GIVEN** no `admin_ip_allowlist_changed` row exists and the allowlist is off
- **WHEN** the application starts
- **THEN** no row SHALL be written

#### Scenario: Turning the allowlist on writes one row
- **GIVEN** no `admin_ip_allowlist_changed` row exists
- **WHEN** the application starts with `2001:db8::/32,203.0.113.7/24`, and then starts again with the same entries in the other order
- **THEN** exactly one row SHALL exist, attributed to the system actor, with `before_state` `{"enabled": false}` and an `after_state` with `enabled` true and the two canonical ranges

#### Scenario: Changing and turning off are recorded with the previous state
- **GIVEN** the newest recorded state is on with one range
- **WHEN** the application starts with a different range, and later starts with `off`
- **THEN** each start SHALL write one row whose `before_state` equals the previous row's `after_state`

#### Scenario: Concurrent starts record one change once
- **GIVEN** the recorded state differs from the active state
- **WHEN** several instances run the recording at the same time with the same active state
- **THEN** exactly one new row SHALL exist

#### Scenario: Concurrent starts with different states keep an unbroken chain
- **WHEN** several instances run the recording at the same time with different active states
- **THEN** ordered by `created_at`, each new row's `before_state` SHALL equal the previous row's `after_state`

#### Scenario: The row names the revision, and a new revision alone is not a change
- **GIVEN** an instance of revision `svc-00001-abc` recorded the active state
- **WHEN** an instance of revision `svc-00002-def` starts with the same allowlist
- **THEN** the existing row's `reason` SHALL be `revision=svc-00001-abc` AND no new row SHALL be written

#### Scenario: A failed recording leaves the allowlist enforced
- **GIVEN** the database is unreachable when the recording runs
- **THEN** the recording SHALL NOT throw AND one ERROR line `event=admin_ip_allowlist_audit_failed` SHALL be logged

#### Scenario: A slow first connection does not lose the change
- **GIVEN** the first two tries to reach the database fail
- **WHEN** the third one succeeds
- **THEN** the change SHALL be recorded once AND no `event=admin_ip_allowlist_audit_failed` line SHALL be logged

#### Scenario: The row is written with the admin module's own grants
- **WHEN** the recording runs on a connection as `admin_app`
- **THEN** the row SHALL be written

### Requirement: The allowlist can be turned off without the panel, a database write or a fixed address

The operator SHALL be able to turn the allowlist off by adding a version that holds `off` to the Secret Manager slot and routing traffic to a new revision. This SHALL NOT need a request to `/admin`, a database write, or any particular client address.

`docs/07-Operations.md` SHALL document how to create the slot, turn the allowlist on, break glass, and find who changed the slot. It SHALL state that:
- a new slot version takes effect at the next instance start, without a deploy;
- the break-glass runs `update-traffic --to-latest` before it creates the new revision, because a service pinned to a named revision retires a new one without starting it, and then binds the variable to the slot's `latest` version again, because a test may have left it on a numbered one;
- no other revision carries a traffic tag while the allowlist is on, because a tagged revision keeps its own URL and its own list;
- a Cloudflare origin secret that is set and matches the Cloudflare rule is a precondition, and the allowlist is turned off before that secret is rotated or rolled back;
- the allowlist is not turned on from a network without a fixed egress address, and how to check that first;
- both address families of a dual-stack client are listed, and Cloudflare's own ranges never are.

#### Scenario: A restart with off reopens the panel
- **GIVEN** an instance that refuses the client's address
- **WHEN** the application starts again with the slot holding `off`
- **THEN** `GET /admin/login` from the same address SHALL be `200`

#### Scenario: The runbook covers the break-glass
- **WHEN** `docs/07-Operations.md` is read
- **THEN** it SHALL contain the allowlist runbook with the slot name, the break-glass commands with `--to-latest` before the `latest` binding, the refusal text an operator would search for, and the origin-secret precondition

