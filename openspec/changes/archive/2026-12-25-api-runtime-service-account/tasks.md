## 1. Inventory (read-only)

- [x] 1.1 List what the runtime identity uses: the service's slots, ambient Google credentials in the backend, jobs, schedulers, Cloud Build, project roles and per-slot grants (design § Context).

## 2. Deploy and provisioning

- [x] 2.1 `deploy-staging.yml`: `--service-account` for the service; comments for the grant-first rule.
- [x] 2.2 Add `dev/scripts/provision-api-sa-staging.sh`.
- [x] 2.3 Point `provision-main-app-staging.sh`, `provision-admin-app-staging.sh` and `admin-totp-key-bootstrap.sh` at the new account.
- [x] 2.4 Pin tests in `MainDataSourceConfigTest`: the service's account, `slots` equals the workflow's slots, no other script names the compute account, no workflow deploys production.
- [x] 2.5 Add `dev/scripts/test-provision-api-sa-staging.sh`: every script mode against a stub `gcloud` (end state, each unexpected grant, each failed read, refused and clean revoke, restore, grant twice), run by `MainDataSourceConfigTest`. Run `slots` and `check` against staging, read-only.

## 3. Docs

- [x] 3.1 docs/07: rollout and rollback, the new-slot runbook, the runtime account per environment. docs/04, docs/10, docs/13 and `dev/docs/sentry-symbol-upload.md`.

## 4. Rollout (operator approval for each step; docs/07 has the commands)

- [x] 4.1 `grant`, before any deploy of this change (2026-12-25).
- [x] 4.2 Branch deploy, then the staging checks (2026-12-25: revision `00578-z9h` runs as `nearyou-api-staging`; health, `/admin/`, logs, Remote Config and one push pass).
- [ ] 4.3 Archive, then merge; the `main` deploy runs as the new account.
- [ ] 4.4 `revoke-compute`.
- [ ] 4.5 Remove `serviceAccountTokenCreator` from the Firebase account; push and Remote Config still work.
- [ ] 4.6 `check` exits 0.
