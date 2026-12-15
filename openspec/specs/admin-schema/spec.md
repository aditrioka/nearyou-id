# admin-schema Specification

## Purpose

The admin-schema capability owns the five admin tables (`admin_users`, `admin_webauthn_credentials`, `admin_sessions`, `admin_webauthn_challenges`, `admin_actions_log`) plus the three FK backfills on operational tables (`reports.reviewed_by`, `moderation_queue.resolved_by`, `chat_messages.redacted_by`) that close the V9/V15-era "deferred to the Phase 3.5 admin-users migration" markers. It ships the schema-layer enforcement of the `csrf_token_hash` invariant via `NOT NULL`, the "admin-user FK ON DELETE SET NULL" invariant via the three validated backfills, and the audit-trail-preservation contract on `admin_actions_log` via `NO ACTION` default (rejecting orphaning admin hard-delete). Role-level access control (`admin_app` REVOKE statements), RLS policies, and the sentinel `system` admin user seed are explicitly out of scope and tracked as operational / follow-up work; this capability is schema-only and ships zero application code, zero seed rows, and zero `GRANT`/`REVOKE` statements.

See [`docs/05-Implementation.md` § Admin Users Schema (lines 636-703)](../../../docs/05-Implementation.md) and [§ Admin Actions Log Schema (lines 1184-1208)](../../../docs/05-Implementation.md) for the canonical schema source; [`docs/07-Operations.md` § Data Access Pattern](../../../docs/07-Operations.md) for the operational `admin_app` REVOKE / GRANT contract; and [`openspec/project.md` § Coding Conventions](../../project.md) for the `csrf_token_hash` and "Admin-user FKs on operational tables must use `ON DELETE SET NULL`" invariants that the V16 migration enforces at the schema layer.
## Requirements
### Requirement: Migration `V16__admin_users.sql` creates the `admin_users` table

The Flyway migration `V16__admin_users.sql` SHALL create the `admin_users` table with the following column shape, matching [`docs/05-Implementation.md:639-650`](../../../docs/05-Implementation.md) verbatim:

```sql
CREATE TABLE admin_users (
    id                     UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    email                  TEXT         NOT NULL UNIQUE,
    display_name           VARCHAR(100) NOT NULL,
    password_hash          TEXT         NOT NULL,                  -- Argon2id
    totp_secret_encrypted  BYTEA,                                  -- AES-256, key in GCP Secret Manager
    webauthn_enrolled      BOOLEAN      NOT NULL DEFAULT FALSE,
    role                   VARCHAR(16)  NOT NULL CHECK (role IN ('owner', 'admin', 'moderator', 'read_only')),
    is_active              BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at             TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_login_at          TIMESTAMPTZ
);
```

The column comments documenting `Argon2id` (`password_hash`) and `AES-256, key in GCP Secret Manager` (`totp_secret_encrypted`) MUST be preserved in the migration file via SQL `COMMENT ON COLUMN` statements so that future schema readers see the encoding contract at the schema layer.

#### Scenario: Post-migration column shape matches canonical

- **WHEN** the integration-test Kotest spec queries `information_schema.columns WHERE table_schema = 'public' AND table_name = 'admin_users'` after the V16 migration has applied
- **THEN** all ten columns exist with the data types, nullability, and default values listed above; `id` is the primary key; `email` has a UNIQUE constraint

#### Scenario: role CHECK rejects unsupported values

- **WHEN** an INSERT is attempted with `role = 'superuser'` (a value not in the allowlist `{'owner', 'admin', 'moderator', 'read_only'}`)
- **THEN** Postgres rejects the insert with a `check_violation` (SQLState `23514`) error referencing the `admin_users_role_check` constraint name

#### Scenario: email UNIQUE rejects duplicate inserts

- **WHEN** two INSERTs into `admin_users` are attempted with identical `email` values
- **THEN** the second insert fails with a `unique_violation` (SQLState `23505`) error

#### Scenario: webauthn_enrolled defaults to FALSE

- **WHEN** an INSERT into `admin_users` omits the `webauthn_enrolled` column
- **THEN** the resulting row has `webauthn_enrolled = FALSE`

#### Scenario: is_active defaults to TRUE

- **WHEN** an INSERT into `admin_users` omits the `is_active` column
- **THEN** the resulting row has `is_active = TRUE`

#### Scenario: password_hash NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_users` is attempted with `password_hash` omitted (or explicitly NULL), all other required columns valid
- **THEN** Postgres rejects the insert with a `not_null_violation` (SQLState `23502`) error

#### Scenario: display_name NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_users` is attempted with `display_name` omitted (or explicitly NULL), all other required columns valid
- **THEN** Postgres rejects the insert with a `not_null_violation` error

### Requirement: Migration creates `admin_webauthn_credentials` with CASCADE on admin deletion

The migration SHALL create the `admin_webauthn_credentials` table with the column shape matching [`docs/05-Implementation.md:652-661`](../../../docs/05-Implementation.md) verbatim:

```sql
CREATE TABLE admin_webauthn_credentials (
    id              UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id        UUID        NOT NULL REFERENCES admin_users(id) ON DELETE CASCADE,
    credential_id   BYTEA       NOT NULL UNIQUE,
    public_key      BYTEA       NOT NULL,
    sign_count      BIGINT      NOT NULL DEFAULT 0,
    device_label    TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_used_at    TIMESTAMPTZ
);
```

`admin_id ... ON DELETE CASCADE` is intentional: when an admin user is removed, all their WebAuthn credentials lose meaning and MUST be removed in the same transaction. This contrasts with operational tables (`reports`, `moderation_queue`, `chat_messages`) which use `ON DELETE SET NULL` to preserve audit history.

#### Scenario: Post-migration column shape matches canonical

- **WHEN** the integration-test Kotest spec queries `information_schema.columns WHERE table_name = 'admin_webauthn_credentials'`
- **THEN** all eight columns exist with the data types, nullability, and defaults listed above

#### Scenario: credential_id UNIQUE rejects duplicate WebAuthn keys

- **WHEN** two INSERTs are attempted with identical `credential_id` BYTEA values
- **THEN** the second insert fails with a `unique_violation` error

#### Scenario: Admin deletion CASCADEs to credentials

- **WHEN** a row in `admin_users` is DELETEd while it has N rows in `admin_webauthn_credentials` referencing it
- **THEN** all N credential rows are removed in the same transaction

### Requirement: Migration creates `admin_sessions` with mandatory `csrf_token_hash` and partial-active index

The migration SHALL create the `admin_sessions` table with the column shape matching [`docs/05-Implementation.md:663-677`](../../../docs/05-Implementation.md) verbatim:

```sql
CREATE TABLE admin_sessions (
    id                   UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id             UUID         NOT NULL REFERENCES admin_users(id) ON DELETE CASCADE,
    session_token_hash   TEXT         NOT NULL UNIQUE,
    csrf_token_hash      TEXT         NOT NULL,
    ip                   INET         NOT NULL,
    user_agent           TEXT,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    last_active_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at           TIMESTAMPTZ  NOT NULL,
    revoked_at           TIMESTAMPTZ
);

CREATE INDEX admin_sessions_admin_idx  ON admin_sessions(admin_id, created_at DESC);
CREATE INDEX admin_sessions_active_idx ON admin_sessions(expires_at) WHERE revoked_at IS NULL;
```

The `csrf_token_hash TEXT NOT NULL` column is the schema-layer enforcement of the `csrf_token_hash` invariant documented at [`openspec/project.md`](../../../openspec/project.md) § Coding Conventions & CI Lint Rules ("Admin sessions: every `INSERT INTO admin_sessions` must populate `csrf_token_hash`"). No Detekt rule for this invariant ships today (verified by inspecting `lint/detekt-rules/src/main/kotlin/` 2026-05-17); the V16 `NOT NULL` constraint is the first concrete enforcement. A future Detekt rule layered on top would catch a NULL writer at compile time instead of at insert time.

The `admin_sessions_active_idx` partial index uses `WHERE revoked_at IS NULL` — an immutable predicate. It MUST NOT be rewritten with `NOW()` or any volatile function in the WHERE clause (per [`openspec/project.md`](../../../openspec/project.md) § Coding Conventions: "Partial indexes: no `NOW()` in `WHERE`").

#### Scenario: Post-migration column shape matches canonical

- **WHEN** the integration-test Kotest spec queries `information_schema.columns WHERE table_name = 'admin_sessions'`
- **THEN** all ten columns exist with the data types, nullability, and defaults listed above

#### Scenario: csrf_token_hash NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_sessions` is attempted with `csrf_token_hash` omitted (or explicitly NULL)
- **THEN** Postgres rejects the insert with a `not_null_violation` (SQLState `23502`) error

#### Scenario: session_token_hash UNIQUE prevents duplicate session tokens

- **WHEN** two INSERTs are attempted with identical `session_token_hash` values
- **THEN** the second insert fails with a `unique_violation` error

#### Scenario: Partial-active index exists with the canonical predicate

- **WHEN** the integration-test Kotest spec queries `pg_indexes WHERE indexname = 'admin_sessions_active_idx'`
- **THEN** the returned `indexdef` includes `WHERE (revoked_at IS NULL)` (the immutable partial predicate)

#### Scenario: Both required indexes exist

- **WHEN** the integration-test Kotest spec queries `pg_indexes WHERE schemaname = 'public' AND tablename = 'admin_sessions'`
- **THEN** the result includes index names `admin_sessions_admin_idx` AND `admin_sessions_active_idx` (in addition to the primary-key index)

#### Scenario: expires_at NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_sessions` is attempted with `expires_at` omitted (or explicitly NULL), all other required columns valid
- **THEN** Postgres rejects the insert with a `not_null_violation` error (session-expiry safety: a NULL expires_at would imply an immortal session)

#### Scenario: ip NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_sessions` is attempted with `ip` omitted (or explicitly NULL)
- **THEN** Postgres rejects the insert with a `not_null_violation` error (audit-trail integrity: every session row carries the originating IP)

#### Scenario: Active partial index is on `expires_at`, not another column

- **WHEN** the integration-test Kotest spec queries `pg_indexes WHERE indexname = 'admin_sessions_active_idx'`
- **THEN** the returned `indexdef` includes `(expires_at)` AS the index column expression (verifies the column choice, not just the partial predicate)

### Requirement: Migration creates `admin_webauthn_challenges` with ceremony CHECK + consumed-guard partial index

The migration SHALL create the `admin_webauthn_challenges` table with the column shape matching [`docs/05-Implementation.md:679-690`](../../../docs/05-Implementation.md) verbatim:

```sql
CREATE TABLE admin_webauthn_challenges (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id     UUID         REFERENCES admin_users(id) ON DELETE CASCADE,
    challenge    BYTEA        NOT NULL,
    ceremony     VARCHAR(16)  NOT NULL CHECK (ceremony IN ('registration', 'authentication')),
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    expires_at   TIMESTAMPTZ  NOT NULL,
    consumed_at  TIMESTAMPTZ
);

CREATE INDEX admin_webauthn_challenges_admin_idx   ON admin_webauthn_challenges(admin_id, created_at DESC);
CREATE INDEX admin_webauthn_challenges_cleanup_idx ON admin_webauthn_challenges(expires_at) WHERE consumed_at IS NULL;
```

`admin_id` is nullable at the schema level; both ceremonies that shipped with `admin-account-security` know their admin and set it when the challenge is issued. `consumed_at` is the replay-guard: a challenge MUST be marked consumed by one conditional UPDATE before its response is verified, and MUST stay consumed whether or not verification succeeds, so it allows a single attempt; attempts with `consumed_at IS NOT NULL` MUST be rejected at the application layer.

The `admin_webauthn_challenges_cleanup_idx` partial index uses `WHERE consumed_at IS NULL` — an immutable predicate suitable for the weekly cleanup query (`DELETE FROM admin_webauthn_challenges WHERE expires_at < NOW() - INTERVAL '1 day' AND consumed_at IS NULL`).

#### Scenario: Post-migration column shape matches canonical

- **WHEN** the integration-test Kotest spec queries `information_schema.columns WHERE table_name = 'admin_webauthn_challenges'`
- **THEN** all seven columns exist with the data types, nullability, and defaults listed above; `admin_id` is nullable

#### Scenario: ceremony CHECK rejects unsupported values

- **WHEN** an INSERT is attempted with `ceremony = 'enrollment'` (not in the allowlist)
- **THEN** Postgres rejects the insert with a `check_violation` error referencing the `admin_webauthn_challenges_ceremony_check` constraint name

#### Scenario: Cleanup partial index exists with canonical predicate

- **WHEN** the integration-test Kotest spec queries `pg_indexes WHERE indexname = 'admin_webauthn_challenges_cleanup_idx'`
- **THEN** the returned `indexdef` includes `WHERE (consumed_at IS NULL)`

#### Scenario: admin_id is nullable

- **WHEN** an INSERT into `admin_webauthn_challenges` is attempted with `admin_id` omitted, `challenge` set, `ceremony = 'registration'`, `expires_at = NOW() + INTERVAL '5 minutes'`
- **THEN** the insert succeeds (the schema allows a NULL `admin_id`; no shipped ceremony writes one)

#### Scenario: ceremony NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_webauthn_challenges` is attempted with `ceremony` omitted
- **THEN** Postgres rejects the insert with a `not_null_violation` error

#### Scenario: expires_at NOT NULL rejects NULL inserts

- **WHEN** an INSERT into `admin_webauthn_challenges` is attempted with `expires_at` omitted
- **THEN** Postgres rejects the insert with a `not_null_violation` error (replay-window safety: a NULL `expires_at` would mean the challenge never times out, defeating the 5-min TTL design)

### Requirement: Migration creates `admin_actions_log` as audit-trail-preserving by design

The migration SHALL create the `admin_actions_log` table with the column shape matching [`docs/05-Implementation.md:1189-1205`](../../../docs/05-Implementation.md) verbatim:

```sql
CREATE TABLE admin_actions_log (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    admin_id      UUID         NOT NULL REFERENCES admin_users(id),
    action_type   VARCHAR(64)  NOT NULL,
    target_type   VARCHAR(32),
    target_id     TEXT,
    reason        TEXT,
    before_state  JSONB,
    after_state   JSONB,
    ip            INET,
    user_agent    TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX admin_actions_admin_idx  ON admin_actions_log(admin_id, created_at DESC);
CREATE INDEX admin_actions_target_idx ON admin_actions_log(target_type, target_id);
CREATE INDEX admin_actions_type_idx   ON admin_actions_log(action_type, created_at DESC);
```

The FK `admin_id UUID NOT NULL REFERENCES admin_users(id)` ships **without** an explicit `ON DELETE` clause. PostgreSQL's default is `NO ACTION`, which rejects an `admin_users` row delete that would orphan an audit row. This matches the docs (which omit the `ON DELETE` clause for this FK by design) and preserves audit-trail history at the schema layer. Application-layer code MUST treat admin-user deletion as a flag-flip on `is_active = FALSE` rather than a row DELETE so that historical audit rows remain referentially valid; the design decision is documented in `design.md` D3.

Immutability of `admin_actions_log` is enforced **in the database for every role** by the V43 triggers (requirement "`admin_actions_log` is append-only for every database role"), with a role-level layer underneath: `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app`, provisioned from `dev/scripts/admin-app-grants.sql` per [`docs/07-Operations.md`](../../../docs/07-Operations.md) § Data Access Pattern. V16 itself carries no `GRANT`/`REVOKE`: role grants are applied operationally, not through Flyway (see D4 in the [admin-schema-bootstrap design](../../changes/archive/2026-05-17-admin-schema-bootstrap/design.md) for the rationale).

#### Scenario: Post-migration column shape matches canonical

- **WHEN** the integration-test Kotest spec queries `information_schema.columns WHERE table_name = 'admin_actions_log'`
- **THEN** all eleven columns exist with the data types, nullability, and defaults listed above

#### Scenario: All three secondary indexes exist

- **WHEN** the integration-test Kotest spec queries `pg_indexes WHERE schemaname = 'public' AND tablename = 'admin_actions_log'`
- **THEN** the result includes index names `admin_actions_admin_idx`, `admin_actions_target_idx`, AND `admin_actions_type_idx` (in addition to the primary-key index)

#### Scenario: admin_id NOT NULL rejects unowned audit rows

- **WHEN** an INSERT into `admin_actions_log` is attempted with `admin_id` omitted (or explicitly NULL)
- **THEN** Postgres rejects the insert with a `not_null_violation` error

#### Scenario: NO ACTION default rejects orphaning admin deletion

- **GIVEN** an `admin_users` row exists AND an `admin_actions_log` row exists referencing that admin
- **WHEN** an attempt is made to DELETE the `admin_users` row
- **THEN** the DELETE fails with a `foreign_key_violation` (SQLState `23503`) error, preserving the audit row

#### Scenario: admin_id FK rejects INSERT pointing to non-existent admin

- **WHEN** an INSERT into `admin_actions_log` is attempted with `admin_id` set to a random UUID that does NOT exist in `admin_users(id)`, all other required columns valid
- **THEN** Postgres rejects the insert with a `foreign_key_violation` (SQLState `23503`) error referencing the `admin_actions_log_admin_id_fkey` constraint (catches the common writer mistake of emitting an audit row before the admin row exists or against a typo'd admin_id)

### Requirement: `admin_app` role REVOKE / GRANT statements are explicitly out of scope

The migration `V16__admin_users.sql` SHALL NOT include `GRANT` or `REVOKE` statements targeting the `admin_app` Postgres role. Role-level access control for the admin tables — including the `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app` layer under the V43 trigger — is provisioned operationally, outside Flyway, from the single source `dev/scripts/admin-app-grants.sql`, applied to staging/production by `dev/scripts/provision-admin-app-staging.sh` per [`docs/08-Roadmap-Risk.md`](../../../docs/08-Roadmap-Risk.md) Pre-Phase 1 #28. The migration is environment-portable: it MUST apply cleanly whether or not `admin_app` exists when Flyway runs — on a fresh integration-test Postgres the role is absent during migration (the backend test harness creates it afterwards from the same grants file), and on staging/production Supabase Postgres it is pre-provisioned.

The required `admin_app` GRANT/REVOKE statements live in `dev/scripts/admin-app-grants.sql` (idempotent; re-run converges), referenced from [`docs/07-Operations.md`](../../../docs/07-Operations.md) § Data Access Pattern.

#### Scenario: Migration applies cleanly without `admin_app` role

- **WHEN** the integration-test Postgres (where `admin_app` does not exist when Flyway runs) executes the V16 migration via Flyway
- **THEN** the migration completes successfully without error AND no `GRANT` or `REVOKE` statement appears in the migration file (verifiable via `grep -i 'grant\|revoke' V16__admin_users.sql` returning empty)

### Requirement: Sentinel `system` admin user seed is explicitly out of scope

The migration SHALL NOT INSERT any rows into `admin_users`. The sentinel `system` admin user row required by the `suspension-unban-worker-audit-log-after-phase-3.5` follow-up — needed to satisfy the `admin_actions_log.admin_id NOT NULL` FK for worker-emitted audit rows — is deferred to the dedicated follow-up change `system-actor-and-worker-audit-rows`. That follow-up will resolve the design tension between `admin_users.password_hash NOT NULL` and the earlier follow-up's "no `password_hash`" sentinel description, plus add the auth-bypass guard CHECK constraint or query-level safeguard.

#### Scenario: No data seeding in V16

- **WHEN** the V16 migration is applied to a fresh Postgres
- **THEN** `SELECT count(*) FROM admin_users` returns `0` AND `SELECT count(*) FROM admin_actions_log` returns `0`

### Requirement: RLS policies on admin tables are explicitly out of scope

The migration SHALL NOT `ALTER TABLE ... ENABLE ROW LEVEL SECURITY` on any admin table. Row-level security for admin tables requires the admin-session identity claim to be readable from `request.jwt.claims` (or analogous Supabase-style session context), which does NOT exist until Admin #2 (`admin-panel-ktor-htmx-bootstrap`) wires session middleware. Enabling RLS now without a configured identity source would effectively deny-all admin-table access, blocking the Admin #2 implementation and any future Flyway-managed schema reads. The canonical defenses for the pre-Admin-#2 window are (a) the dedicated `admin_app` DB role with scoped GRANTs (out of scope per the prior requirement), and (b) network-layer IAP (per [`docs/07-Operations.md`](../../../docs/07-Operations.md) § Security Layer 1).

A follow-up change accompanying or following Admin #2 / Admin #3 will land RLS policies on the admin tables once an identity source exists.

#### Scenario: No RLS enablement in V16

- **WHEN** the integration-test Kotest spec queries `pg_class c JOIN pg_namespace n` for the five admin tables with `relrowsecurity` flag
- **THEN** `relrowsecurity` is FALSE for `admin_users`, `admin_webauthn_credentials`, `admin_sessions`, `admin_webauthn_challenges`, AND `admin_actions_log`

### Requirement: `admin_actions_log` is append-only for every database role

Migration `V43__admin_actions_log_immutable.sql` SHALL install on `admin_actions_log`:

- a `BEFORE UPDATE OR DELETE … FOR EACH ROW` trigger named `admin_actions_log_immutable`;
- a `BEFORE TRUNCATE … FOR EACH STATEMENT` trigger named `admin_actions_log_no_truncate`.

Both SHALL execute a function that raises an exception (SQLSTATE `P0001`) whose message contains `admin_actions_log is append-only`. The guard SHALL NOT depend on the connecting role: it binds the table owner (the migrator role), the main API's `main_app` role, `admin_app`, and any future role. INSERT SHALL remain unaffected.

The migration SHALL contain no `GRANT` or `REVOKE` (`admin_app`'s grants stay operational; `main_app`'s are in V47), and SHALL be idempotent (`CREATE OR REPLACE FUNCTION`, `DROP TRIGGER IF EXISTS` before each `CREATE TRIGGER`), so a staging branch deploy can re-apply it.

The only sanctioned bypasses SHALL be:

- the table owner's `ALTER TABLE admin_actions_log DISABLE TRIGGER …`, in a reviewed one-off (e.g. an approved retention purge), never from application code;
- on the local/CI test database only, a migrator (owner) session's `SET session_replication_role = replica`, on a connection of its own that a test-cleanup block opens and closes.

Neither `main_app` nor `admin_app` SHALL be able to use either bypass: neither owns a table, neither is a superuser or a member of Supabase's privileged role, and both are refused `SET session_replication_role` (SQLSTATE `42501`). Only the table owner keeps them: the migrator role (`postgres` on Supabase, logically `flyway_migrator`) holds the `DISABLE TRIGGER` DDL and, on Supabase, `SET session_replication_role` (allowed to the privileged `postgres` role by `supautils`). The serving process does not hold the migrator credentials (`database-role-separation`). Application source SHALL NOT issue `DISABLE TRIGGER` or `session_replication_role`.

#### Scenario: UPDATE of an audit row is rejected for the table owner
- **GIVEN** an `admin_actions_log` row
- **WHEN** the table-owner role (the migrator role) runs `UPDATE admin_actions_log SET reason = … WHERE id = <row>`
- **THEN** the statement SHALL fail with SQLSTATE `P0001` and a message containing `admin_actions_log is append-only`
- **AND** the row SHALL be unchanged

#### Scenario: DELETE of an audit row is rejected for the table owner
- **GIVEN** an `admin_actions_log` row
- **WHEN** the table-owner role runs `DELETE FROM admin_actions_log WHERE id = <row>`
- **THEN** the statement SHALL fail with SQLSTATE `P0001` AND the row SHALL still exist

#### Scenario: TRUNCATE is rejected
- **WHEN** the table-owner role runs `TRUNCATE admin_actions_log`
- **THEN** the statement SHALL fail with SQLSTATE `P0001`

#### Scenario: INSERT still works
- **WHEN** any role with INSERT privilege inserts a well-formed `admin_actions_log` row
- **THEN** the insert SHALL succeed

#### Scenario: Re-applying V43 is clean
- **GIVEN** V43 already applied
- **WHEN** the V43 file is executed again
- **THEN** it SHALL complete without error AND exactly the two triggers SHALL exist on `admin_actions_log`, enabled, and still reject UPDATE/DELETE/TRUNCATE

#### Scenario: The test-cleanup bypass is session-scoped
- **GIVEN** the migrator role on the test database
- **WHEN** a DELETE on `admin_actions_log` runs inside the `session_replication_role = replica` cleanup block
- **THEN** the DELETE SHALL succeed
- **AND** after the block, a DELETE from another session SHALL again fail with SQLSTATE `P0001`

#### Scenario: Application source never issues a bypass
- **WHEN** the backend production sources (`backend/ktor/src/main/kotlin`) are scanned
- **THEN** no file SHALL contain `DISABLE TRIGGER` or `session_replication_role`

