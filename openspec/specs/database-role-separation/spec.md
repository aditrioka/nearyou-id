# database-role-separation Specification

## Purpose
Keep the serving API away from the keys to the schema. The main API pool connects as `main_app`, a role that owns nothing: it has DML on the app tables and nothing more, so it cannot run DDL, set `session_replication_role = replica` or switch off the append-only guard on `admin_actions_log`. Flyway runs outside the serving process, as the table owner (the migrator, `postgres` on Supabase), in a pre-deploy job that runs as its own service account, so the serving container does not hold the owner password. The CI test lane runs the suites as `main_app`, so a missing grant fails there rather than on staging. Origin: #657 (change `db-runtime-role-split`).
## Requirements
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

### Requirement: `main_app` cannot change the schema or bypass the audit-log guard

`main_app` SHALL own no object. It SHALL hold no `CREATE` on any schema (`public`, `extensions`, `private` or any other) or on the database, and it SHALL NOT be a member of Supabase's `supabase_privileged_role`. As a result it cannot run DDL on app objects and cannot set `session_replication_role`.

#### Scenario: DDL is refused
- **WHEN** `main_app` runs `CREATE TABLE` in `public`, `ALTER TABLE admin_actions_log DISABLE TRIGGER admin_actions_log_immutable`, `DROP TRIGGER admin_actions_log_immutable ON admin_actions_log`, or `CREATE OR REPLACE FUNCTION admin_actions_log_reject_mutation() …`
- **THEN** each statement SHALL fail with SQLSTATE `42501`
- **AND** both V43 triggers SHALL remain installed and enabled

#### Scenario: No CREATE anywhere
- **WHEN** the catalog is checked after V47
- **THEN** `has_schema_privilege('main_app', <schema>, 'CREATE')` SHALL be false for every schema
- **AND** `has_database_privilege('main_app', current_database(), 'CREATE')` SHALL be false

#### Scenario: The replica-mode bypass is refused
- **WHEN** `main_app` runs `SET session_replication_role = replica`
- **THEN** the statement SHALL fail with SQLSTATE `42501`

### Requirement: The main API pool connects as `main_app`

`Application.module()` SHALL build the main API pool, the Koin `DataSource` that every main-module repository uses, from the secret resolved via `SecretResolver.resolve("main-app-db-connection-string")`:

- The env var is `MAIN_APP_DB_CONNECTION_STRING`. The staging deploy binds it from `staging-main-app-db-connection-string`. The production binding from `main-app-db-connection-string` is deferred (see "Production provisioning is deferred").
- The value is a libpq URI. It SHALL be parsed by `DbConfig.fromPostgresUri` with the pool size from `db.maxPoolSize`, and parse errors SHALL NOT echo the value.
- When the secret is unset or blank, boot SHALL fail unless `ktor.environment` is one of the local environments `test`, `dev` or `development`. The error SHALL name the slot. An unset environment counts as production, and a typo also fails.
- In a local environment the pool SHALL fall back to `db.url` / `db.user` / `db.password` and log `event=main_pool_fallback` at WARN.
- Outside a local environment, a connection string whose user is not `main_app` SHALL fail boot. The Supavisor pooler form `main_app.<project-ref>` counts as `main_app`. The error SHALL name the slot and that user and SHALL NOT echo the password.

The admin module keeps its own `admin_app` pool, unchanged.

#### Scenario: The slot is set
- **WHEN** `main-app-db-connection-string` resolves to `postgresql://main_app:<password>@db.example.test:5432/postgres?sslmode=require`
- **THEN** the main pool SHALL connect to `jdbc:postgresql://db.example.test:5432/postgres?sslmode=require` as user `main_app`

#### Scenario: The slot is missing on staging
- **GIVEN** `ktor.environment` is `staging`, or `production`, or unset, or `prod`
- **WHEN** the main-app connection string is unset or blank
- **THEN** boot SHALL fail with an error naming `main-app-db-connection-string`

#### Scenario: A deployed slot for another role is refused
- **GIVEN** `ktor.environment` is `staging`, or `production`, or unset, or `prod`
- **WHEN** the main-app connection string connects as `postgres`
- **THEN** boot SHALL fail with an error naming `main-app-db-connection-string` and `postgres`
- **AND** the error SHALL NOT contain the password

#### Scenario: Local environments fall back
- **GIVEN** `ktor.environment` is `test`, `dev` or `development`
- **WHEN** the main-app connection string is unset
- **THEN** the main pool SHALL use the `db.*` credentials and log `event=main_pool_fallback`

### Requirement: Migrations run under the migrator credentials, outside the serving process

`db.url` / `db.user` / `db.password` (`DB_URL` / `DB_USER` / `DB_PASSWORD`) SHALL be the migrator credentials: the role that owns the app objects and runs Flyway (`postgres` on Supabase, logically `flyway_migrator`). The main pool SHALL NOT use them outside the local fallback.

The application entry point SHALL accept a single `migrate` argument. With it, the application SHALL:

- run Flyway (`classpath:db/migration`) against the migrator credentials, using Flyway's own connections and not a Hikari pool;
- on a validation failure, log `event=flyway_validate_failed` at ERROR. When at least one validation error is a FAILED migration and every other one is a pending migration, `repair()` and migrate again. Any other error (checksum drift, also next to a FAILED row, or a same-version row from another branch's deploy) SHALL fail the run without `repair()`, so the history is not realigned and the deploy stops;
- exit without starting the HTTP server: non-zero when migration fails, zero otherwise.

Without the argument it SHALL start the server exactly as before.

`RUN_FLYWAY_ON_STARTUP=true` SHALL remain a local verification switch. It runs the same migration routine with the migrator credentials before the pools are used, never on the main pool. Outside a local environment it SHALL fail boot before migrating.

The staging deploy SHALL:

1. run the built image as a Cloud Run Job with the `migrate` argument and only the migrator slots bound, as the dedicated service account `nearyou-migrate-staging`, and wait for it;
2. deploy the service only after the job succeeds;
3. on a failed job, point at the job's executions in Cloud Logging and SHALL NOT copy the job's log lines into the Actions log, which is public.

The service SHALL bind `MAIN_APP_DB_CONNECTION_STRING` and SHALL NOT bind `DB_URL`, `DB_USER`, `DB_PASSWORD` or `RUN_FLYWAY_ON_STARTUP`.

Read access to `staging-db-password` SHALL belong to the migrate service account, not to the service's runtime service account. The runtime account SHALL never be granted that slot. Code running in a serving container SHALL NOT be able to reach it indirectly either: neither the runtime account nor any account whose key the service holds can act as the migrate account (see the runtime-account requirement).

#### Scenario: The migrate argument applies migrations and exits
- **GIVEN** a database with pending migrations and the migrator credentials in `DB_URL` / `DB_USER` / `DB_PASSWORD`
- **WHEN** the application is started with the single argument `migrate`
- **THEN** the pending migrations SHALL be applied
- **AND** the process SHALL exit with status 0 without binding the HTTP port

#### Scenario: The startup switch is refused outside local environments
- **GIVEN** `ktor.environment` is not `test`, `dev` or `development`
- **WHEN** the service boots with `RUN_FLYWAY_ON_STARTUP=true`
- **THEN** boot SHALL fail before any migration runs

#### Scenario: Checksum drift fails the run without repair
- **GIVEN** an applied migration whose recorded checksum differs from its file, and no FAILED migration
- **WHEN** the migrate routine runs
- **THEN** it SHALL fail with a validation error
- **AND** the recorded checksum SHALL be unchanged

#### Scenario: Drift next to a FAILED migration still fails without repair
- **GIVEN** an applied migration whose recorded checksum differs from its file, and another migration recorded as FAILED
- **WHEN** the migrate routine runs
- **THEN** it SHALL fail with a validation error
- **AND** the recorded checksum and the FAILED row SHALL be unchanged

#### Scenario: A FAILED migration is repaired and retried
- **GIVEN** a migration recorded as FAILED whose SQL can now apply, with or without pending migrations after it
- **WHEN** the migrate routine runs
- **THEN** the FAILED row SHALL be removed and the migrations applied, leaving no failed row

#### Scenario: A failed migration fails the job
- **WHEN** the migrate run cannot apply a migration
- **THEN** the process SHALL exit with a non-zero status

#### Scenario: The runtime service account cannot read the owner password
- **WHEN** the IAM policy of `staging-db-password` is read
- **THEN** `roles/secretmanager.secretAccessor` SHALL list the migrate service account
- **AND** it SHALL NOT list the service's runtime service account

#### Scenario: The serving revision holds no owner credentials
- **WHEN** `.github/workflows/deploy-staging.yml` is read
- **THEN** a step SHALL deploy and execute (`--wait`) a Cloud Run Job with `--args=migrate`, the `staging-db-url`, `staging-db-user` and `staging-db-password` secrets and `--service-account` set to the `nearyou-migrate-staging` account, before the `gcloud run deploy` step
- **AND** the `gcloud run deploy` step SHALL bind `MAIN_APP_DB_CONNECTION_STRING=staging-main-app-db-connection-string:latest`
- **AND** that step SHALL NOT bind `DB_URL`, `DB_USER`, `DB_PASSWORD` or `RUN_FLYWAY_ON_STARTUP`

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

### Requirement: Staging provisioning of the `main_app` login

`dev/scripts/provision-main-app-staging.sh` SHALL be idempotent and SHALL never print, pass on a command line or write to disk the password or the connection string. It SHALL:

- create the `staging-main-app-db-password` slot from a random hex value when it is absent;
- add a `staging-main-app-db-connection-string` version built in a pipe from the `staging-db-url` host, port and database, with `sslmode=require`, the user `main_app` and the password slot;
- create the `nearyou-migrate-staging` service account when it is absent, and grant it `roles/secretmanager.secretAccessor` on `staging-db-url`, `staging-db-user`, `staging-db-password` and the `main_app` password slot;
- grant the Cloud Run runtime service account `roles/secretmanager.secretAccessor` on the connection-string slot only;
- run a one-shot Cloud Run Job, as the migrate service account and the migrator role, that creates `main_app` with LOGIN and the slot's password, or alters an existing `main_app` to LOGIN with that password.

#### Scenario: Owner-slot dev jobs run as the migrate account
- **WHEN** `provision-main-app-staging.sh`, `provision-admin-app-staging.sh` or `promote-staging-user.sh` creates a Cloud Run Job that binds `staging-db-password`
- **THEN** that job SHALL run with `--service-account` set to the `nearyou-migrate-staging` account

#### Scenario: Re-running converges
- **GIVEN** the script already ran
- **WHEN** it runs again
- **THEN** it SHALL keep the existing password
- **AND** it SHALL re-sync the role's password and LOGIN to the slot
- **AND** it SHALL complete without error

### Requirement: Production provisioning is deferred

When production is provisioned, the production deploy SHALL run the same split as staging: a pre-deploy Cloud Run Job `nearyou-migrate-prod`, running as its own service account with the unprefixed `db-url` / `db-user` / `db-password` slots and the `migrate` argument, then the service binding `MAIN_APP_DB_CONNECTION_STRING` from `main-app-db-connection-string` and no `DB_*`, with the production `main_app` login provisioned like staging's. The production service SHALL run as its own least-privilege account, `nearyou-api-prod`, under the same rules as staging's runtime account, and never as the default compute account.

Until then this change SHALL NOT add a production deploy workflow, and a production revision SHALL refuse to boot without the slot (see the main-pool requirement); that refusal is the gate.

Blocker category (c), a product decision pending with the operator: production spend is gated behind the feature-complete-on-staging checklist (`docs/08` Open Decision #36, #556). Tracked in #554 (production environment and `deploy-production.yml`).

#### Scenario: Production without the slot does not serve
- **GIVEN** `ktor.environment` is `production`
- **WHEN** `MAIN_APP_DB_CONNECTION_STRING` is unset
- **THEN** boot SHALL fail with an error naming `main-app-db-connection-string`

#### Scenario: No production deploy exists yet
- **WHEN** `.github/workflows/` is listed
- **THEN** it SHALL contain no production deploy workflow, so no production service runs as any account

### Requirement: The staging service runs as a least-privilege runtime account

The staging deploy SHALL run the service as the dedicated service account `nearyou-api-staging`, never as the default compute service account. That account SHALL hold `roles/secretmanager.secretAccessor` on exactly the Secret Manager slots the deploy binds to the service, granted per slot, and no project-level role.

No service account whose key the service holds SHALL be able to act as another service account. The Firebase Admin account (`staging-firebase-admin-sa`) SHALL NOT hold `roles/iam.serviceAccountTokenCreator`, `roles/iam.serviceAccountUser` or another role that grants it, on the project. Removing that role and the compute account's slot access are operator steps after the merge deploy (docs/07); until `check` exits 0, the path through the Firebase key remains (#710).

`dev/scripts/provision-api-sa-staging.sh` SHALL be idempotent, SHALL never read a secret value, and SHALL take the slot list from `.github/workflows/deploy-staging.yml`. It SHALL:

- print the slots the service binds (`slots`);
- create the account when it is absent and grant it those slots (`grant`);
- report, read-only, whether the end state holds, and exit non-zero when it does not (`check`);
- remove the default compute account's access from every slot (`revoke-compute`), and refuse to do so while a revision that has traffic or a tag runs as another account;
- give the default compute account the service's slots back for a rollback (`restore-compute`).

#### Scenario: The deploy names the runtime account
- **WHEN** `.github/workflows/deploy-staging.yml` is read
- **THEN** the `gcloud run deploy` step SHALL pass `--service-account` set to the `nearyou-api-staging` account

#### Scenario: The script's slots are the deploy's slots
- **WHEN** `provision-api-sa-staging.sh slots` runs
- **THEN** it SHALL print exactly the slots in that step's `--set-secrets`
- **AND** the list SHALL NOT contain `staging-db-password`

#### Scenario: No provisioning script grants the default compute account
- **WHEN** the scripts in `dev/scripts/` are read
- **THEN** only `provision-api-sa-staging.sh` SHALL name the default compute account

#### Scenario: The end state is checked on staging
- **GIVEN** the rollout steps in docs/07 have run
- **WHEN** the operator runs `provision-api-sa-staging.sh check`
- **THEN** it SHALL exit with status 0: the runtime account has no project role and reads exactly the bound slots, the service runs as it, and the compute account reads no slot

#### Scenario: An unexpected grant fails the check
- **GIVEN** the end state, plus one of: an account other than the migrate account that can read `staging-db-password`, through the slot or through a project-level Secret Manager role; a project role of the Firebase Admin account beyond its three Firebase roles; a project role of the default compute account beyond `roles/editor`; a group, domain or public member on the project or a slot; a binding on a service account itself
- **WHEN** the operator runs `provision-api-sa-staging.sh check`
- **THEN** it SHALL name the unexpected grant and exit non-zero

#### Scenario: Revoking too early is refused
- **GIVEN** a revision with traffic that runs as the default compute account
- **WHEN** the operator runs `provision-api-sa-staging.sh revoke-compute`
- **THEN** it SHALL exit non-zero without changing a binding

