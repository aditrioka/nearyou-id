## ADDED Requirements

### Requirement: The admin module connects as the scoped `admin_app` role on its own pool

`Application.module()` SHALL mount `admin(...)` on a dedicated connection pool that connects as the scoped `admin_app` Postgres role, separate from the main API pool. The pool SHALL be built from the secret resolved via `SecretResolver.resolve("admin-app-db-connection-string")` (env `ADMIN_APP_DB_CONNECTION_STRING`; the deploy binds it from `staging-admin-app-db-connection-string` in staging and `admin-app-db-connection-string` in production). The secret holds a libpq URI (`postgresql://user:password@host:port/db?params`). It SHALL be parsed into a JDBC URL plus a separate user and password, and parse errors SHALL NOT echo the value. The pool SHALL hold at most 3 connections.

When the secret is unresolved:

- in the local environments (`test`, `dev`, `development`), `admin(...)` SHALL fall back to the main pool and log `event=admin_pool_fallback` at WARN;
- in every other environment (`staging`, `production`, an unset `ktor.environment`, which defaults to `production`, or a typo), startup SHALL fail with an error naming the missing slot and the `ADMIN_APP_DB_CONNECTION_STRING` env var.

Collaborators that `Application.module()` builds and passes into `admin(...)` SHALL keep the main pool: the CSAM repository and takedown service, and the data-export worker. (The RevenueCat granter it also passes holds no data source.)

The `admin_app` privileges SHALL be single-sourced in `dev/scripts/admin-app-grants.sql`. The staging/production provisioning script SHALL apply that file. The file SHALL grant only `SELECT` and `INSERT` on `admin_actions_log` and SHALL `REVOKE UPDATE, DELETE, TRUNCATE ON admin_actions_log FROM admin_app`.

The backend test harness SHALL create an `admin_app` role on the test database from the same file. The shared admin route test harness (`withAdminApp`) SHALL mount `admin(...)` on that role's pool by default, so every admin route suite fails when the admin module touches a table the file does not grant.

#### Scenario: Staging refuses to boot without the admin connection string
- **GIVEN** `KTOR_ENV=staging` (or `production`, or an environment name outside `test`/`dev`/`development`) AND `ADMIN_APP_DB_CONNECTION_STRING` unset
- **WHEN** the application starts
- **THEN** startup SHALL fail with an error naming the `admin-app-db-connection-string` slot and `ADMIN_APP_DB_CONNECTION_STRING`

#### Scenario: Local and test runs fall back to the main pool
- **GIVEN** `KTOR_ENV=test` (or `dev`, `development`) AND `ADMIN_APP_DB_CONNECTION_STRING` unset or blank
- **WHEN** the application starts
- **THEN** the admin module SHALL mount on the main pool AND a WARN log `event=admin_pool_fallback` SHALL be emitted

#### Scenario: The connection string parses into JDBC credentials without leaking
- **WHEN** `postgresql://admin_app:<password>@db.example.test:5432/postgres?sslmode=require` is parsed
- **THEN** the JDBC URL SHALL be `jdbc:postgresql://db.example.test:5432/postgres?sslmode=require`, the user `admin_app`, and the password the (percent-decoded) `<password>`
- **AND** a malformed value SHALL be rejected with an error message that does not contain it
- **AND** the parsed config's string form SHALL NOT contain the password

#### Scenario: Admin actions write audit rows through the admin_app role
- **GIVEN** the admin module mounted on the `admin_app` pool
- **WHEN** an admin logs in and performs a state-changing action whose audit row the admin module writes itself (e.g. suspending a user)
- **THEN** the corresponding `admin_actions_log` rows SHALL be inserted over the `admin_app` connection
- **AND** audit rows written by a collaborator that keeps the main pool (the CSAM takedown service) are out of this scenario

#### Scenario: The admin_app role cannot rewrite or erase audit rows
- **GIVEN** a connection as `admin_app`
- **WHEN** it runs `UPDATE`, `DELETE` or `TRUNCATE` on `admin_actions_log`, or `SET session_replication_role = replica`
- **THEN** each statement SHALL fail with SQLSTATE `42501`

#### Scenario: Admin route suites run under the scoped grants
- **GIVEN** the test harness has applied `dev/scripts/admin-app-grants.sql` to the test database's `admin_app` role
- **WHEN** any admin route suite boots the admin module through `withAdminApp` without overriding the admin data source
- **THEN** every admin repository query SHALL execute as `admin_app`
