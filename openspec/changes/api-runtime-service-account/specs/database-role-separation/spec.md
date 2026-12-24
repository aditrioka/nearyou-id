## ADDED Requirements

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

## MODIFIED Requirements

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
