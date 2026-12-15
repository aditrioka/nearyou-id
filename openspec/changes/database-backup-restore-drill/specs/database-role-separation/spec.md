## MODIFIED Requirements

### Requirement: Migration V47 creates the `main_app` runtime role and its privileges

Migration `V47__main_app_runtime_role.sql` SHALL create the role `main_app` with `NOLOGIN` when no role of that name exists. It SHALL NOT set a password. It SHALL NOT grant `SUPERUSER`, `CREATEDB`, `CREATEROLE`, `REPLICATION` or `BYPASSRLS`, or membership in any role. When `main_app` already exists with one of those attributes or with a membership in any role, V47 SHALL fail with an error that names `main_app`, before it grants anything. LOGIN and the password are set out of band by the provisioning script.

V47 SHALL grant `main_app`, for objects in schema `public` that the migrating role owns and that are not extension members:

- `USAGE` on schema `public`;
- `SELECT`, `INSERT`, `UPDATE` and `DELETE` on every ordinary and partitioned table, except the two tables below;
- `SELECT` and `INSERT` only on `admin_actions_log`, followed by `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM main_app`;
- no privilege on `flyway_schema_history`;
- `SELECT` on every view and materialized view;
- `USAGE` and `SELECT` on every sequence;
- `EXECUTE` on every routine.

V47 SHALL set the migrating role's default privileges in schema `public`, with no `FOR ROLE`, so that later objects start with the same grants: `SELECT`, `INSERT`, `UPDATE`, `DELETE` on tables, `USAGE`, `SELECT` on sequences, and `EXECUTE` on functions.

V47 SHALL grant `main_app` nothing outside schema `public`. It SHALL be re-runnable without error.

V50 (`V50__deletion_log_append_only.sql`) SHALL narrow one of these grants: `REVOKE UPDATE, DELETE, TRUNCATE ON deletion_log FROM main_app`, so that `main_app` holds `SELECT` and `INSERT` only on `deletion_log`.

#### Scenario: main_app can read and write an app table
- **GIVEN** V47 applied
- **WHEN** a `main_app` connection runs SELECT, INSERT, UPDATE and DELETE on `posts`
- **THEN** each statement SHALL succeed

#### Scenario: Every owned app table is covered
- **WHEN** the catalog is checked after the full migration set
- **THEN** for every table in `public` that the migrating role owns, other than `admin_actions_log`, `deletion_log` and `flyway_schema_history` and excluding extension members, `main_app` SHALL hold each of `SELECT`, `INSERT`, `UPDATE` and `DELETE`, checked one privilege at a time (`has_table_privilege` with a list is true when any one is held)

#### Scenario: The audit log is append-only for main_app at the privilege layer
- **WHEN** `main_app` runs `INSERT` and then `SELECT` on `admin_actions_log`
- **THEN** both SHALL succeed
- **AND WHEN** `main_app` runs `UPDATE`, `DELETE` or `TRUNCATE` on `admin_actions_log`
- **THEN** each SHALL fail with SQLSTATE `42501`

#### Scenario: The deletion log is append-only for main_app
- **GIVEN** V50 applied
- **WHEN** `main_app` runs `INSERT` and then `SELECT` on `deletion_log`
- **THEN** both SHALL succeed
- **AND WHEN** `main_app` runs `UPDATE`, `DELETE` or `TRUNCATE` on `deletion_log`
- **THEN** each SHALL fail with SQLSTATE `42501`

#### Scenario: main_app cannot read the Flyway history
- **WHEN** `main_app` runs `SELECT` on `flyway_schema_history`
- **THEN** the statement SHALL fail with SQLSTATE `42501`

#### Scenario: A table created by a later migration is granted automatically
- **GIVEN** V47 applied
- **WHEN** the migrating role creates a new table in `public`
- **THEN** `main_app` SHALL hold `SELECT`, `INSERT`, `UPDATE` and `DELETE` on it with no further grant

#### Scenario: The role carries no elevated attribute
- **WHEN** `pg_roles` is read for `main_app`
- **THEN** `rolsuper`, `rolcreatedb`, `rolcreaterole`, `rolreplication` and `rolbypassrls` SHALL all be false
- **AND** `main_app` SHALL be a member of no role

#### Scenario: An elevated main_app is refused
- **GIVEN** `main_app` exists with `CREATEDB`, or as a member of `pg_read_all_data`
- **WHEN** the V47 file is executed
- **THEN** it SHALL fail with an error naming `main_app`

#### Scenario: Re-applying V47 is clean
- **GIVEN** V47 already applied and `main_app` already existing with LOGIN
- **WHEN** the V47 file is executed again
- **THEN** it SHALL complete without error
- **AND** `main_app` SHALL keep LOGIN and its password
- **AND** once V50 is executed again after it, the grants above SHALL hold (V47 alone grants `UPDATE` and `DELETE` on `deletion_log` again; Flyway never re-applies a migration)

### Requirement: The backend test lane runs the suites as `main_app`

The CI `test` job SHALL run with `DB_USER=main_app` and `DB_MIGRATOR_USER` set to the test database's owner role. The CI Supabase-parity lane SHALL run `dev/scripts/main-app-role-check.sql` after it has applied every migration on Supabase's PostgreSQL major version, and SHALL fail unless the check reports `ok = t`.

The backend test bootstrap SHALL:

- probe the database and run Flyway with the migrator credentials (`DB_MIGRATOR_USER`, password `DB_MIGRATOR_PASSWORD` falling back to `DB_PASSWORD`);
- when `DB_URL` is a localhost database, give `main_app` LOGIN with the test password (`DB_PASSWORD`), whatever `DB_USER` is, so the V47 smoke test can connect as `main_app` locally too.

Suites whose subject is schema or owner behaviour SHALL use migrator connections. Those are migration smoke tests, realtime RLS run as `authenticated`, test-role provisioning, owner-only DDL and EXPLAIN checks, the audit-log cleanup bypass, and seeding and cleanup that delete from `deletion_log`, which V50 forbids `main_app`. Every other suite SHALL connect as `DB_USER`, so in CI the main-module code under test runs with `main_app`'s privileges.

#### Scenario: The Supabase-parity lane checks the runtime role
- **WHEN** the parity lane has applied every migration
- **THEN** `dev/scripts/main-app-role-check.sql` SHALL report `ok = t`: `main_app` has no elevated attribute, no membership, owns nothing, holds CREATE nowhere, holds V47's privileges, as V50 narrows them, on every app object and its default privileges, and no excess grant
- **AND** a stray grant such as TRUNCATE on an app table SHALL make it report `ok = f`

#### Scenario: CI connects the suites as main_app
- **WHEN** the CI `test` job runs the backend suites
- **THEN** connections built from `DB_USER` SHALL authenticate as `main_app`
- **AND** a main-module repository that touched an object `main_app` holds no privilege on SHALL fail its suite

#### Scenario: The audit-log cleanup bypass uses a migrator connection
- **WHEN** a suite deletes its own `admin_actions_log` rows through `withAuditLogImmutabilityBypassed`
- **THEN** the delete SHALL run on a migrator connection inside `session_replication_role = replica`
- **AND** that connection SHALL be closed when the block ends, so no other session runs with the setting

#### Scenario: Local runs keep the owner by default
- **WHEN** the backend suites run without `DB_USER` set
- **THEN** they SHALL connect as `postgres`, as before
