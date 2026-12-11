## ADDED Requirements

### Requirement: `admin_actions_log` is append-only for every database role

Migration `V43__admin_actions_log_immutable.sql` SHALL install on `admin_actions_log`:

- a `BEFORE UPDATE OR DELETE … FOR EACH ROW` trigger named `admin_actions_log_immutable`;
- a `BEFORE TRUNCATE … FOR EACH STATEMENT` trigger named `admin_actions_log_no_truncate`.

Both SHALL execute a function that raises an exception (SQLSTATE `P0001`) whose message contains `admin_actions_log is append-only`. The guard SHALL NOT depend on the connecting role: it binds the table owner (the main API role), `admin_app`, and any future role. INSERT SHALL remain unaffected.

The migration SHALL contain no `GRANT` or `REVOKE` (role grants stay operational), and SHALL be idempotent (`CREATE OR REPLACE FUNCTION`, `DROP TRIGGER IF EXISTS` before each `CREATE TRIGGER`), so a staging branch deploy can re-apply it.

The only sanctioned bypasses SHALL be:

- the table owner's `ALTER TABLE admin_actions_log DISABLE TRIGGER …`, in a reviewed one-off (e.g. an approved retention purge), never from application code;
- on the local/CI test database only, a superuser session's `SET session_replication_role = replica`, scoped to a test-cleanup block and restored before the connection is reused.

`admin_app` SHALL NOT be able to use either bypass: it owns no table, is not a superuser, and is refused `SET session_replication_role` (SQLSTATE `42501`). The main API role, as table owner, keeps the `DISABLE TRIGGER` DDL capability, and on Supabase also `SET session_replication_role` (allowed to the privileged `postgres` role by `supautils`), until the planned role split (`main_app` / `flyway_migrator`, `openspec/project.md` § Coding Conventions, tracked in #657); application source SHALL NOT issue `DISABLE TRIGGER` or `session_replication_role`.

#### Scenario: UPDATE of an audit row is rejected for the table owner
- **GIVEN** an `admin_actions_log` row
- **WHEN** the table-owner role (the main API role) runs `UPDATE admin_actions_log SET reason = … WHERE id = <row>`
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
- **GIVEN** a superuser connection on the test database
- **WHEN** a DELETE on `admin_actions_log` runs inside the `session_replication_role = replica` cleanup block
- **THEN** the DELETE SHALL succeed
- **AND** after the block, a DELETE on the same connection SHALL again fail with SQLSTATE `P0001`

#### Scenario: Application source never issues a bypass
- **WHEN** the backend production sources (`backend/ktor/src/main/kotlin`) are scanned
- **THEN** no file SHALL contain `DISABLE TRIGGER` or `session_replication_role`

## MODIFIED Requirements

### Requirement: Migration creates `admin_actions_log` as audit-trail-preserving by design

The migration SHALL create the `admin_actions_log` table with the column shape matching [`docs/05-Implementation.md:1189-1205`](../../../../../docs/05-Implementation.md) verbatim:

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

Immutability of `admin_actions_log` is enforced **in the database for every role** by the V43 triggers (requirement "`admin_actions_log` is append-only for every database role"), with a role-level layer underneath: `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app`, provisioned from `dev/scripts/admin-app-grants.sql` per [`docs/07-Operations.md`](../../../../../docs/07-Operations.md) § Data Access Pattern. V16 itself carries no `GRANT`/`REVOKE`: role grants are applied operationally, not through Flyway (see `design.md` D4 for the rationale).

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

The migration `V16__admin_users.sql` SHALL NOT include `GRANT` or `REVOKE` statements targeting the `admin_app` Postgres role. Role-level access control for the admin tables — including the `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app` layer under the V43 trigger — is provisioned operationally, outside Flyway, from the single source `dev/scripts/admin-app-grants.sql`, applied to staging/production by `dev/scripts/provision-admin-app-staging.sh` per [`docs/08-Roadmap-Risk.md`](../../../../../docs/08-Roadmap-Risk.md) Pre-Phase 1 #28. The migration is environment-portable: it MUST apply cleanly whether or not `admin_app` exists when Flyway runs — on a fresh integration-test Postgres the role is absent during migration (the backend test harness creates it afterwards from the same grants file), and on staging/production Supabase Postgres it is pre-provisioned.

The required `admin_app` GRANT/REVOKE statements live in `dev/scripts/admin-app-grants.sql` (idempotent; re-run converges), referenced from [`docs/07-Operations.md`](../../../../../docs/07-Operations.md) § Data Access Pattern.

#### Scenario: Migration applies cleanly without `admin_app` role

- **WHEN** the integration-test Postgres (where `admin_app` does not exist when Flyway runs) executes the V16 migration via Flyway
- **THEN** the migration completes successfully without error AND no `GRANT` or `REVOKE` statement appears in the migration file (verifiable via `grep -i 'grant\|revoke' V16__admin_users.sql` returning empty)
