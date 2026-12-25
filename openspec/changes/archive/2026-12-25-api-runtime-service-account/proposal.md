## Why

The staging API runs as the default compute service account, which holds project `roles/editor` (#710). #657 took the owner database password away from the serving revision, but only its direct read path. Two indirect paths remain (read-only check, 2026-12-25):

- **`roles/editor` on the runtime account.** It includes `iam.serviceAccounts.actAs` and `run.jobs.create` / `run.jobs.run`. Code in the serving container could start a Cloud Run job as `nearyou-migrate-staging` and read `staging-db-password`.
- **The Firebase Admin key in the container.** `FIREBASE_ADMIN_SA` is a key of `firebase-adminsdk-fbsvc`, which holds project-level `roles/iam.serviceAccountTokenCreator` (Firebase's default). With that key, code could mint an access token for `nearyou-migrate-staging`. Changing the runtime account alone does not close this. It is not in the issue; it was found in this inventory.

## What Changes

- **A dedicated runtime account, `nearyou-api-staging`.** It holds `roles/secretmanager.secretAccessor` on the 25 slots the service binds, and no project role. `deploy-staging.yml` deploys the service with `--service-account`.
- **`dev/scripts/provision-api-sa-staging.sh`** (operator-run, idempotent, reads no secret value): `grant`, `check`, `revoke-compute`, `restore-compute`. It reads the slot list from `deploy-staging.yml`, so there is no second list to keep in sync.
- **Operator steps after the deploy:** remove the compute account's per-slot grants, and remove `serviceAccountTokenCreator` from the Firebase account. Each has a written rollback (docs/07).
- **The scripts that grant the runtime account** (`provision-main-app-staging.sh`, `provision-admin-app-staging.sh`, `admin-totp-key-bootstrap.sh`) name the new account. `provision-admin-app-staging.sh` grants the one slot the service binds instead of four.
- **Docs:** docs/04, docs/07, docs/10, docs/13 and the Sentry runbook.

The compute account keeps `roles/editor`: other Google-managed services may depend on it, so that is the operator's call (#710).

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `database-role-separation`: the service runs as a least-privilege runtime account (new requirement); the owner password has no indirect path from the serving container; the production deferral covers the runtime account.

## Impact

- **Ops:** `.github/workflows/deploy-staging.yml`, one new script and its offline test, three edited scripts.
- **Tests:** two source pins and the offline script test in `MainDataSourceConfigTest`.
- **Backend, admin, mobile, schema, API:** no change. The backend calls no Google API with ambient credentials.
- **Schedulers and jobs:** no change. All eleven Cloud Scheduler jobs use `scheduler-invoker-staging`; the migrate, backup and restore jobs have their own accounts.
- **Order matters:** the `grant` step must run before the first deploy of this branch or of `main` with this change, or that deploy fails (the old revision keeps serving).

Refs #710. The issue closes when `check` exits 0 after the rollout, not at the merge: two of its action items run after the merge deploy.
