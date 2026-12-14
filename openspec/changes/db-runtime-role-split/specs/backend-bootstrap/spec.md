## MODIFIED Requirements

### Requirement: Koin module installed

A Koin module SHALL be installed at startup. Subsequent feature changes register their bindings into it. The module MUST register at least a `javax.sql.DataSource` (HikariCP) singleton: the main API pool, connected as the `main_app` role through the `main-app-db-connection-string` secret (`MAIN_APP_DB_CONNECTION_STRING`; `database-role-separation`). In the local `test` / `dev` / `development` environments, when that secret is unset, the pool falls back to environment variables `DB_URL` / `DB_USER` / `DB_PASSWORD`. Its max pool size is 10 by default, env-tunable via `DB_MAX_POOL_SIZE` (the docs/11 §3.2 small-per-instance-pool rule; the original 20 predates the Supavisor connection-budget sizing).

#### Scenario: Koin available for injection
- **WHEN** the application has started and `application.koin` is referenced
- **THEN** a non-null `Koin` instance is returned

#### Scenario: DataSource resolvable
- **WHEN** the application has started and `org.koin.ktor.ext.inject<DataSource>()` is called
- **THEN** a non-null `HikariDataSource` is returned
