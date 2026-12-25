## Context

Inventory of `nearyou-staging`, read-only, 2026-12-25.

| What | Runs as | Needs from the runtime account |
|---|---|---|
| Service `nearyou-backend-staging` | default compute account | 25 secret slots |
| Jobs `nearyou-migrate-staging`, `nearyou-backup-staging`, `nearyou-backup-verify-staging` | their own accounts | nothing |
| Jobs `seed-smoke-user-*` (2) and `dev-openai-latency-50`, last run April and May 2026 | default compute account | leftovers, no schedule |
| Cloud Scheduler (11 jobs) | `scheduler-invoker-staging` | nothing |
| Cloud Build | default compute account by default; last builds 2026-04-26, both failed | nothing; CI builds on GitHub runners |

What the backend does with Google APIs:

- **FCM, Remote Config, Cloud Vision:** explicit key JSON from a slot, never ambient credentials.
- **`CloudRegionProbe`:** the metadata server's region path, which needs no IAM.
- **Logs:** stdout, shipped by Cloud Run. **Traces:** Grafana Cloud, with a token from a slot.
- **Cloud Tasks, Pub/Sub, Cloud Storage:** not used. Files go to R2 with its own keys.

The audit log holds no admin-activity entry by the compute account in the last 365 days. Data-access logs are off, so secret reads do not show there.

## Goals / Non-Goals

**Goals:** code in the serving container cannot reach another service account; a written, tested order and rollback.

**Non-Goals:** removing `roles/editor` from the compute account; the deployer's and Test Lab's roles (their keys are not in the container); production.

## Decisions

### D1. Per-slot grants and no project role

A project-level `secretAccessor` would also open `staging-db-password` and the backup keys. `roles/logging.logWriter`, `cloudtrace.agent` and `artifactregistry.reader` are not needed: Cloud Run's own agent does that work.

### D2. The deploy workflow is the slot list

The script reads the `gcloud run deploy` step. A second list would drift, and the failure would be a refused deploy. `MainDataSourceConfigTest` runs the script's `slots` mode and compares it with the workflow, so a change to that step's shape fails CI.

### D3. Remove `serviceAccountTokenCreator` from the Firebase account

The Admin SDK signs with the private key in its JSON. It needs that role only to sign custom tokens without a key, and the backend mints no custom token. The account keeps `firebase.sdkAdminServiceAgent`, `firebaseauth.admin` and `cloudconfig.admin`, which hold no permission to act as another account. Alternative considered: a new Firebase account with FCM and Remote Config roles only. That needs a new key and a slot rotation, for no further gain on this path.

### D4. Compute grants go last, behind a guard

A revision keeps the account it was deployed with. If the compute account loses its slots while an old revision has traffic, that revision cannot start a new instance. `revoke-compute` refuses while any revision with traffic or a tag runs as another account.

### D5. Rollback needs an explicit account

`gcloud run deploy` without `--service-account` keeps the account the service already has, so redeploying an older commit does not restore the compute account. The rollback names it (docs/07).

### D6. `check` uses allowlists

It fails on anything unexpected in what the container can reach: a role of the API, compute or Firebase account, a reader of the owner password, a group or public member, or a binding on a service account. It does not audit the roles of accounts the container holds no key for. Today the project has no organization, group member or binding on a service account, so each of those counts as unexpected.

## Risks / Trade-offs

- **A slot is added to the deploy without its grant** → the deploy fails and the old revision keeps serving. The workflow comment and docs/07 name the one command to run.
- **IAM bindings take up to a few minutes to apply** → the runbook waits two minutes after `grant`.
- **Something unseen uses the compute account's slot access** → `restore-compute` restores the service's slots. The nine slots the service does not bind are listed in docs/07.
- **Firebase adds the role back** (for example when the console regenerates its account) → `check` reports it.

## Migration Plan

docs/07 § Runtime service account of the API: rollout steps 1–7 and the rollback for each.
