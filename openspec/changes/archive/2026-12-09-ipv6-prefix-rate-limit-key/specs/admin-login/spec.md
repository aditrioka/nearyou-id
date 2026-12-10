## MODIFIED Requirements

### Requirement: Login POST is throttled per client IP and per submitted email

The system SHALL throttle `POST /admin/login` through the shared `RateLimiter.tryAcquireByKey` sliding-window primitive (the `rate-limit-infrastructure` capability). The throttle runs after the form is parsed and the oversized-field 400 guard has run, and BEFORE any `admin_users` lookup, Argon2id verify, TOTP verify, session insert or audit-row write. It applies three tiers, in this order:

1. **Per client IP**: at most 10 attempts per rolling 15 minutes, keyed `{scope:rate_admin_login}:{ip:<hashed-ip>}`, where `<hashed-ip>` is `rateLimitIpHash(call.clientIp)`: the `IpHasher` hash of the client IP, with an IPv6 address bucketed by its /64 (`rate-limit-infrastructure`), never the raw IP.
2. **Per submitted email (burst)**: at most 5 attempts per rolling 15 minutes, keyed `{scope:rate_admin_login}:{email:<email-hash>}`, where `<email-hash>` is the SHA-256 base64url hash of the exact submitted `email` field (the same `email_hash` the email-not-found log line carries; no case folding, since the admin lookup is an exact match).
3. **Per submitted email (sustained lockout)**: at most 20 attempts per rolling 24 hours, keyed `{scope:rate_admin_login_lockout}:{email:<email-hash>}`.

The first tier that is exhausted SHALL answer, and later tiers SHALL NOT be consulted for that attempt. So a throttled attempt has used one slot in each earlier tier and none in any later tier. Only failed attempts SHALL count: when the credential checks succeed and a session is created, the attempt SHALL hand back the slot it took in each of the three tiers. That way the operator's own logins and the staging smoke scripts never consume throttle budget, and the counters say nothing about legitimate activity on an address. None of the keys is a daily-quota key (no `_day` scope suffix): they are rolling windows, not WIB-staggered calendar-day resets.

Independently of the rate tiers, at most 2 login credential checks SHALL run at once per application instance. A credential check is everything from the throttle tiers through the Argon2id and TOTP verifies. The per-IP tier alone cannot bound concurrent Argon2id work. An attacker who holds many real addresses (an IPv6 range wider than a /64, a proxy pool) gets a fresh IP bucket per /64 or per IPv4 address. While the `cloudflare-origin-secret` slot is unset, `call.clientIp` also still trusts a client-supplied `CF-Connecting-IP` (the fail-soft mode of the `client-ip-extraction` capability). So this gate is what keeps a many-address spray from exhausting instance memory (19 MiB per verify against a ~128 MiB heap) or CPU. A POST that cannot obtain a permit within 2 seconds SHALL be shed: it is answered as a throttled attempt with `axis=concurrency` and `Retry-After: 60`, before any limiter call, `admin_users` lookup or hash work. A permit SHALL be returned on every outcome (success, credential failure, throttle, error), so the gate never leaks capacity.

A throttled (or shed) attempt SHALL:
- respond `429 Too Many Requests` with a `Retry-After` header carrying the exhausted tier's retry-after in whole seconds;
- re-render the login page with the throttle message `Too many login attempts. Try again in N min.` (N = Retry-After seconds divided by 60, rounded up) in the login page's single error-banner slot;
- emit one structured WARN line at the application logger carrying `event=admin_login_throttled`, `axis` ∈ {`ip`, `email`, `email_lockout`, `concurrency`}, `email_hash`, `ip`, `user_agent` and `retry_after_s`. The client-controlled `ip` and `user_agent` values SHALL be emitted quoted, with `"`, `\`, CR and LF escaped, so a crafted header cannot forge additional fields. The line SHALL NOT carry the plaintext email, the submitted password or the submitted TOTP code;
- write NO `admin_actions_log` row: no admin actor has been identified, and V16's `admin_id NOT NULL` forbids an unowned row, consistent with design D14's email-not-found path;
- create no session and set no cookie, even when the submitted credentials are correct.

Because every tier is evaluated before the account lookup, the throttled response (status, headers and body) SHALL be identical whether or not the submitted email belongs to an admin. Throttling is not a credential failure mode, and the 200 no-enumeration contract for credential failures is unchanged.

The throttle SHALL fail open, consistent with `rate-limit-infrastructure`. When the limiter admits because Redis is unreachable (the `RedisRateLimiter` fail-soft path) or because the environment binds `NoOpRateLimiter`, the login proceeds through the normal credential checks. The admin module SHALL receive its limiter as a required wiring parameter (no default), and production wiring SHALL pass the shared env-aware rate limiter.

#### Scenario: Eleventh attempt from one IP within 15 minutes is throttled

- **GIVEN** 10 login attempts from client IP `203.0.113.7` within the last 15 minutes, each with a different email
- **WHEN** an 11th attempt arrives from `203.0.113.7` with a fresh email
- **THEN** the response status SHALL be 429
- **AND** the response SHALL carry a `Retry-After` header whose value is a positive integer number of seconds no greater than 900
- **AND** the response body SHALL contain the throttle message and the login form

#### Scenario: Sixth attempt for one email within 15 minutes is throttled across IPs

- **GIVEN** 5 login attempts for `email=target@nearyou.id` within the last 15 minutes, each from a different client IP
- **WHEN** a 6th attempt for `target@nearyou.id` arrives from yet another client IP
- **THEN** the response status SHALL be 429 with a `Retry-After` header no greater than 900 seconds

#### Scenario: Sustained attempts on one email trip the 24-hour lockout tier

- **GIVEN** 20 failed attempts for one email over the last 24 hours, spaced so that no 15-minute window holds more than 5
- **WHEN** a 21st attempt for that email arrives in a fresh 15-minute window
- **THEN** the response status SHALL be 429
- **AND** the `Retry-After` value SHALL exceed 900 seconds (the lockout tier answered, not the burst tier)
- **AND** the emitted log line SHALL carry `axis=email_lockout`

#### Scenario: A throttled attempt with correct credentials does not log in

- **GIVEN** an active admin whose email has exhausted its burst tier
- **WHEN** the client POSTs that admin's correct email, password and current TOTP code
- **THEN** the response status SHALL be 429
- **AND** no `Set-Cookie: __Host-admin_session` header SHALL be present
- **AND** no `admin_sessions` row and no `admin_actions_log` row SHALL be inserted for the attempt

#### Scenario: Throttled response is identical for an existing and a phantom email

- **GIVEN** an existing admin email and a phantom email (no `admin_users` row), each with an exhausted burst tier
- **WHEN** one more attempt is POSTed for each
- **THEN** both responses SHALL have status 429
- **AND** both bodies SHALL be byte-identical when the `Retry-After`-derived minute count is equal
- **AND** neither response SHALL carry a header or body marker that distinguishes the two

#### Scenario: Throttled attempt emits the structured WARN line and no audit row

- **GIVEN** the application's log capture (Logback `ListAppender` or equivalent)
- **WHEN** an attempt is throttled on the email burst tier with password `P@ssw0rd!Secret` and TOTP `123456`
- **THEN** a WARN-level line SHALL be captured containing `event=admin_login_throttled`, `axis=email`, `email_hash=`, `ip=`, `user_agent=` and `retry_after_s=`
- **AND** the line SHALL NOT contain the plaintext submitted email, `P@ssw0rd!Secret` or `123456`
- **AND** no `admin_actions_log` row SHALL be inserted for the attempt

#### Scenario: Client-controlled log fields cannot forge extra fields

- **GIVEN** an attempt throttled on the IP tier whose `User-Agent` header carries `throttle-probe axis=email "x`
- **WHEN** the throttle WARN line is emitted
- **THEN** the line SHALL carry `user_agent="throttle-probe axis=email \"x"` (quoted, inner quote escaped) and a quoted `ip`
- **AND** the line SHALL contain exactly one unquoted `axis=` field: the tier that actually answered

#### Scenario: A non-IP CF-Connecting-IP never keys the IP tier

- **GIVEN** the IP-tier bucket for the raw string `203.0.113.7 axis=email "x` is full
- **WHEN** an attempt for an unknown email carries that string as `CF-Connecting-IP`
- **THEN** the attempt SHALL NOT be throttled: `call.clientIp` never resolves to a value that is not an IP literal from a header rung (`client-ip-extraction`)

#### Scenario: A successful login hands its slots back

- **GIVEN** an active admin
- **WHEN** the admin logs in successfully 6 times within 15 minutes from one client IP
- **THEN** none of the 6 attempts SHALL be throttled
- **AND** afterwards the IP, email-burst and email-lockout buckets for that IP and email SHALL each be empty

#### Scenario: A credential check beyond the concurrency gate is shed before any other work

- **GIVEN** every credential-check permit is held by in-flight checks for longer than the 2-second wait
- **WHEN** another login POST arrives
- **THEN** the response SHALL be 429 with `Retry-After: 60` and the throttle message
- **AND** the limiter SHALL NOT have been called for this attempt, and the emitted WARN line SHALL carry `axis=concurrency`

#### Scenario: The concurrency gate never leaks a permit

- **WHEN** a sequence of login POSTs ends in a success, a wrong password, an unknown email, an oversized field (400) and a throttle (429)
- **THEN** afterwards every credential-check permit SHALL be available again

#### Scenario: Throttle keys use the hash-tag shape and never the raw IP

- **WHEN** an attempt from client IP `203.0.113.7` with email `target@nearyou.id` passes through all three tiers
- **THEN** the limiter SHALL be called with exactly the keys `{scope:rate_admin_login}:{ip:<IpHasher.hash("203.0.113.7")>}`, `{scope:rate_admin_login}:{email:<sha256-base64url("target@nearyou.id")>}` and `{scope:rate_admin_login_lockout}:{email:<same hash>}`, in that order
- **AND** no key SHALL contain the substring `203.0.113.7` or `target@nearyou.id`

#### Scenario: An IP-throttled attempt consumes no email slot

- **GIVEN** client IP `203.0.113.7` has exhausted its IP tier
- **WHEN** it POSTs an attempt for `target@nearyou.id`
- **THEN** the response status SHALL be 429 and the email tiers SHALL NOT be consulted
- **AND** a subsequent attempt for `target@nearyou.id` from a different, unthrottled IP SHALL still be admitted to the credential checks (its burst tier is untouched)

#### Scenario: Throttle fails open when the limiter admits

- **GIVEN** the admin module is wired with a limiter that always admits (the `NoOpRateLimiter` binding, the same outcome `RedisRateLimiter` returns when Redis is unreachable)
- **WHEN** 12 attempts arrive from one client IP for one email within a minute
- **THEN** no response SHALL have status 429
- **AND** every attempt SHALL receive the normal credential-check outcome (the generic 200 error page for wrong credentials)

#### Scenario: Oversized fields are rejected before the throttle

- **WHEN** a login POST carries an `email` field longer than the oversized-input limit
- **THEN** the response SHALL be the existing 400, and no throttle slot SHALL be consumed
