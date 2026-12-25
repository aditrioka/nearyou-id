# 13 — Test Matrix (layer → command → environment → stage)

**Status:** canonical. This is the **single source of truth** for *which* test/check runs *where* and at *which* stage. It is reconciled against the actual CI definition in [`../.github/workflows/`](../.github/workflows/) — when CI changes, update this file in the same PR. Skill prose about running tests (`verify-loop` §D, `openspec-apply-change`, `mobile-ui-foundation`, `audit-burndown`) points here instead of each carrying a partial, drifting copy.

The recurring failure this file prevents: an agent runs *a* gate, it greens, and a check that only runs in CI (or only with a particular tag filter) reds after merge — or a layer (iOS) that CI never gates drifts red undetected.

---

## 1. CI ground truth (`.github/workflows/`)

| Workflow | Trigger | Path scope | Jobs |
|---|---|---|---|
| **`ci.yml`** | `pull_request` → `main` | none — every PR triggers it (so `merge-gate` always reports); a `changes` job computes `code=true/false` to skip heavy lanes on docs-only diffs | `changes`, `readme-sync` (warn-only), `lint`, `test`, `migrate-supabase-parity`, `merge-gate` |
| **`ios-test.yml`** | `workflow_dispatch` only (since 2026-12-10, STG-42) | none (not PR-triggered) | `ios-test` (`macos-15`, Xcode 26.3 pinned via `DEVELOPER_DIR`; `iosSimulatorArm64Test` + `linkDebugFrameworkIosSimulatorArm64`). Run it on a branch when no Mac is at hand. It left PR CI because macOS arm64 runners were too slow and capacity-starved for a required check |
| **`deploy-staging.yml`** | `push` → `main` + `workflow_dispatch` | all main pushes | `deploy` (Docker build/push → migrate Cloud Run Job `nearyou-migrate-staging` (`--args=migrate`, owner slots only; a failure stops the deploy) → `gcloud run deploy`, service as `main_app` (#657) under the `nearyou-api-staging` SA (#710)). Only `main` writes the BuildKit `type=gha` cache; a branch deploy reads it |
| **`gradle-cache.yml`** | `push` → `main` + `workflow_dispatch`; `pull_request` only when the PR edits this file | none | `test` (compiles what `ci.yml`'s `lint` + `test` build and runs ktlint + detekt, with every Test task disabled, then saves the Gradle User Home cache that PR jobs restore). Not a test job |
| **`device-run.yml`** | `pull_request` → `main`, once per PR: `opened` / `reopened` / `ready_for_review` (non-draft), or the `device-run` label added; not on later pushes. Plus `workflow_dispatch` | `mobile/**`, `shared/**`, `scripts/**`, self | `device-run` (build staging-debug APK + Firebase Test Lab **Robo** crawl, posts a PR comment; opt out with the `skip-device-run` label). A PR that stays draft gets device evidence only from the `device-run` label: add it on the final head, and remove and re-add it to run again. Marking a PR ready (`/opsx:apply` runs `gh pr ready` at the end of implementation) runs it by itself, so don't also add the label then: that spends the quota twice. |
| **`instrumented-test.yml`** | same triggers as `device-run.yml` | `mobile/**`, `shared/**`, `scripts/**`, self | `instrumented-test` (build staging-debug app + androidTest APKs, run `src/androidInstrumentedTest` on a Firebase Test Lab device via `scripts/test_android.sh`, one edited-in-place PR comment + screenshot artifact; same `skip-device-run` opt-out) |
| **`staging-keep-warm.yml`** | `schedule` (Mon–Fri 01:17 UTC = 08:17 WIB) + `workflow_dispatch` | none (not PR-triggered) | `ping` (GET staging `/health/ready` with retry, red on non-200; keeps Supabase Free + Upstash Free from idling; not a test job — `07-Operations.md` § Staging keep-warm ping) |
| **`claude.yml`** | `@claude` mentions on issue/PR events | none | not a test job |

**`merge-gate`** (`needs: [changes, lint, test, migrate-supabase-parity]`, `if: always()`) is the **sole** ruleset-required status check. `changes` is in its `needs` on purpose, so a path-filter bug that silently skips every heavy lane cannot pass the gate by accident.

**Gradle cache.** `setup-gradle` saves the Gradle User Home only from the default branch, and the PR jobs are read-only. `gradle-cache.yml` writes it on every push to `main`. Every PR Gradle job restores the newest entry: `ci.yml`'s `test` matches it by job id, the other jobs by OS. The entry holds the resolved dependencies, the Android artifact transforms, compiled build-logic, and the local build cache (`org.gradle.caching=true`) with the compile and lint outputs of `main`. So a PR recompiles only what it changed. Test results never enter the cache, because `gradle-cache.yml` runs no tests, so PR tests always execute. A PR that edits `gradle-cache.yml` also runs it, writing a PR-scoped entry that only that PR's reruns can read.

**The deploy's dependency resolution is still cold.** The Dockerfile's BuildKit `--mount=type=cache` mounts are not exported by `cache-to: type=gha`. A cold resolve, in a fresh Gradle cache or the deploy, never reaches `repo.maven.apache.org`. Both `settings.gradle.kts` and `build-logic/settings.gradle.kts` list Google's Maven Central mirror (`maven-central.storage-download.googleapis.com`) ahead of Central and the Gradle Plugin Portal, and Robolectric's own `android-all-instrumented` download in `mobile/app` + `shared/resources` uses the same mirror (`robolectric.dependency.repo.url`). `repo.maven.apache.org`'s shared-egress HTTP 429s failed CI and deploys before ([#674](https://github.com/aditrioka/nearyou-id/issues/674)). A `429` from `repo.maven.apache.org` in a log means either a repository list lost the mirror or the artifact is newer than the mirror's last sync. A 5xx from the mirror is transient: rerun the job.

**Actions cache budget.** The repository has 10 GB. Entries nobody reads for 7 days expire, and past the cap the least recently read go first. The Gradle entries are read by every PR run, so they outlast the write-once BuildKit layers that each `main` deploy adds. Branch deploys write nothing.

---

## 2. The matrix

| Check / test | Layer | Command (canonical) | Stage | In local pre-push gate? | CI-only? |
|---|---|---|---|---|---|
| ktlint | lint/static | `./gradlew ktlintCheck` | pre-merge | ✅ | no |
| detekt (incl. custom rules) | lint/static | `./gradlew detekt` (root task — no `:mobile:app:detekt`) | pre-merge | ✅ | no |
| detekt-rules unit tests | lint/static (JVM) | `:lint:detekt-rules:test` | pre-merge | ✅ | no |
| backend Ktor (JVM + DB + Redis) | backend unit + backend DB | `./gradlew test -Dkotest.tags='!network'` (CI: plus the `:mobile:app` variant selection in the next row) | pre-merge | ⚠️ partial — needs local PG/Redis (auto-started in cloud sessions by `scripts/session_start.sh`) | no |
| **Dockerfile ↔ settings module-copy guard** | infra/build | `./dev/scripts/check-dockerfile-module-copies.sh` | pre-merge (lint lane) | ❌ | **yes** |
| **admin static-asset integrity** | admin static | `sha256sum -c htmx.min.js.SHA256SUMS` + inventory diff (in `backend/ktor/.../admin/static/`) | pre-merge (lint lane) | ❌ | **yes** |
| **`/opsx:*` thin-wrapper guard** | tooling/static | `./dev/scripts/check-opsx-wrappers.sh` | pre-merge (lint lane) | ❌ | **yes** |
| **supabase-parity Flyway migrate** | migration | `flyway/flyway:10 migrate` on a parity-init DB (`postgis/postgis:17-3.5`, Supabase's major version); `dev/scripts/supabase-api-roles-check.sql` must report `ok = f` with real grants at V43 and `ok = t` after V44 (#547); `dev/scripts/realtime-policy-probe.sql` must fail with `42501` at V44 and, after V45, evaluate the realtime join policy as `authenticated`: a seeded participant allowed, an unknown user denied (#661); `dev/scripts/main-app-role-check.sql` must report `ok = t` after the full migrate (V47, #657); then, when the PR touches `dev/backup/`, a migration, the hard-delete worker or `ci.yml`, the backup + restore drill `dev/backup/local-drill.sh` on its own throwaway containers (#534, also runnable locally with Docker alone) | pre-merge | ❌ (Docker) | **yes** |
| README module sync | docs/static | `dev/scripts/sync-readme.sh --check` (warn-only) | pre-merge | ➖ manual | no |
| `verifyBusinessModulesNoOtel` | infra/static | root task, wired to `./gradlew check`; CI's `lint` job names it directly (CI runs no `check`) | pre-merge (lint lane) | ✅ (via `check`) | no |
| mobile JVM/Robolectric unit | mobile unit | CI: `:mobile:app:testStagingDebugUnitTest` + `:mobile:app:testDevReleaseUnitTest`, not all six variants (`-x :mobile:app:test`), plus `:mobile:app:compileProductionReleaseKotlinAndroid`. The pair covers every variant difference the tests see: staging vs non-staging (only `staging` ships a Firebase config, so `FirebaseClientConfigTest` branches on the flavor), debug vs release (release excludes the Robolectric `*ScreenTest`s and so guards that exclude list), and every flavor source set (`src/dev`, `src/staging`, `src/stagingDebug`). `production` adds no source set and no test reads its values, so it only compiles (Kotlin, manifest merge, resource linking): it is the one flavor with no overrides, and every `buildConfigField` is declared per flavor, so a field or resource added to `dev` + `staging` only breaks it alone. Locally: the §4 set | pre-merge (CI `test` job) | ⚠️ add for mobile diffs | no |
| device Robo crawl | mobile instrumented | `scripts/run_on_device.sh` → Firebase Test Lab Robo | pre-merge (mobile/shared paths; once per PR, or on the `device-run` label) | ➖ via script (needs creds) | surfaced in CI; not in gate |
| on-device instrumented | mobile instrumented | `scripts/test_android.sh` (local: adb device, else `FARM=firebase`; cloud: Firebase Test Lab) | pre-merge (mobile/shared paths; once per PR, or on the `device-run` label) | ➖ via script (needs a device or creds) | surfaced in CI; not in gate |
| **iOS sim / K-Native** | iOS | `:mobile:app:iosSimulatorArm64Test` + `:mobile:app:linkDebugFrameworkIosSimulatorArm64` | pre-push (diffs touching the mobile surface) | ✅ for mobile diffs, on a Mac (macOS + Xcode only) | no — not in PR CI since 2026-12-10 (STG-42). The manual `ios-test.yml` runs it on demand. iOS stays in the "100 %" gate under Android-first sequencing (`docs/08` Open Decision #37). `:shared:*` / `:infra:*` iOS actuals outside `:mobile:app` still verify locally |
| staging deploy + boot Flyway | staging/deploy | Docker build + `gcloud run deploy` | **post-merge** | ❌ | yes |

Legend: ✅ in gate · ❌ not in gate · ⚠️ in gate with caveat · ➖ not gate-shaped.

---

## 3. The exact backend tag filter — read this before claiming "CI-equivalent"

CI runs the backend lane as:

```
./gradlew test :mobile:app:testStagingDebugUnitTest :mobile:app:testDevReleaseUnitTest \
  :mobile:app:compileProductionReleaseKotlinAndroid -x :mobile:app:test -Dkotest.tags='!network'
```

(The `-x` and the three `:mobile:app` tasks only narrow the mobile variants, §2; every other module runs its full `test`.)

- It **excludes only `@Tags("network")`** specs (upstream JWKS flakes). **`@Tags("database")` specs RUN in CI** against the Postgres+PostGIS (`:5433`) + Redis (`:6379`) service containers.
- `!network` ≠ `!database`. A local run with `-Dkotest.tags='!database'` **skips the DB specs CI runs** → greens locally, reds in CI (this exact trap broke an admin nav-count test, [#355](https://github.com/aditrioka/nearyou-id/pull/355); see project memory `feedback_ci_test_lane_excludes_network_not_database`).
- A bare `:backend:ktor:test` (no `-Dkotest.tags`) runs **all** tags locally, so it is CI-equivalent on the tag axis *provided a reachable Postgres+Redis* — but see §5 for the dev-DB-pollution caveat.
- Comma is **not** a valid kotest tag separator (5.x grammar is `&`/`|`/`!`).
- **Run a single spec / subset:** `./gradlew :backend:ktor:test -Dkotest.filter.specs='*.SpecName'` — the `*.` dot-prefix is required (`*SpecName` matches nothing), comma lists don't work (run one at a time), and a non-matching filter **silently reports `BUILD SUCCESSFUL` with zero tests** → confirm `build/test-results/test/TEST-<fqcn>.xml` exists (project memory `reference_kotest_gradle_single_spec`). For an area subset use `--tests "id.nearyou.app.admin.*"`.

---

## 4. The local pre-push gate, and how it differs from CI

CLAUDE.md's pre-push gate:

```bash
./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test
# mobile diffs additionally (staging is the only flavor with a Firebase config):
./gradlew :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest
```

CI runs **more** than this. The gate does **not** cover (each has bitten `main` before):

1. **Dockerfile ↔ `settings.gradle.kts` module-copy guard** — a new non-mobile-gated `include(":infra:X")` without a matching Dockerfile `COPY` passes the gate + test lane but **breaks every staging/prod deploy** ([#313](https://github.com/aditrioka/nearyou-id/pull/313); memory `reference_backend_docker_copy_list_vs_settings`). Run `./dev/scripts/check-dockerfile-module-copies.sh` when you touch `settings.gradle.kts` or `infra/`.
2. **admin static-asset SHA256SUMS + inventory** — editing `backend/ktor/.../admin/static/*` without re-pinning the manifest fails CI's lint lane only ([#290](https://github.com/aditrioka/nearyou-id/pull/290); memory `reference_admin_static_asset_sha256_ci_check`). `shasum -a 256 -c htmx.min.js.SHA256SUMS` + refresh `admin.css` on every CSS edit.
3. **supabase-parity Flyway migrate** — Docker-based, on PG 17 like Supabase; catches migrations relying on un-established Supabase state, and checks that `anon` / `authenticated` hold privileges before V44 and none after it (`dev/scripts/supabase-api-roles-check.sql`), and that `authenticated` can evaluate the realtime join policy (`dev/scripts/realtime-policy-probe.sql`), and that the `main_app` runtime role has exactly its V47 privileges (`dev/scripts/main-app-role-check.sql`). On pull requests that change `dev/backup/`, a migration, the hard-delete worker or `ci.yml`, the same job runs `dev/backup/local-drill.sh`; run it locally after a migration that adds a schema, extension or role.
4. **CI's `test` job** runs every module's `test` (every `infra:*` suite, `:shared:*`, the two `:mobile:app` variants in §2) and compiles the `production` flavor; the gate names only `:backend:ktor:test` + `:lint:detekt-rules:test`.
   4b. **`/opsx:*` thin-wrapper guard** — `.claude/commands/opsx/*.md` must delegate to their `openspec-*` skill and stay ≤12 body lines (`dev/scripts/check-opsx-wrappers.sh`, lint lane only; #539).
5. **iOS** is not in PR CI. Its `ios-test` lane ran on every mobile PR inside `merge-gate` from 2026-10-04 until 2026-12-10, when it moved to the manual `ios-test.yml` (STG-42) because GitHub's macOS arm64 runners were too slow and capacity-starved for a required check.
   - The PR-time iOS gate is local: on a Mac, run `:mobile:app:iosSimulatorArm64Test` + `:mobile:app:linkDebugFrameworkIosSimulatorArm64` before pushing a diff that touches the mobile surface (`mobile/`, `shared/`, the mobile `infra/*` modules, `iosApp/`, Gradle build inputs).
   - When no Mac is at hand, run the manual `ios-test.yml` workflow on the branch.
   - Without one of the two, the iOS flow tests drift red on `main` undetected again, as they did before the lane existed ([#348](https://github.com/aditrioka/nearyou-id/issues/348)/[#318](https://github.com/aditrioka/nearyou-id/issues/318)). A `:shared:*` / mobile `:infra:*` iOS actual is only exercised through `:mobile:app`'s binary, so run that module's own `iosSimulatorArm64Test` locally when touching it. New iOS flow tests start Koin via the shared `startFlowTestKoin` harness (`mobile/app/src/iosTest/.../screens/FlowTestKoin.kt`) — a screen gaining a cross-screen `koinInject` adds its default fake there.

---

## 5. CI-equivalent local run (avoid dev-DB false-fails)

Running the gate against the **long-lived dev DB** false-fails ~26 isolation-dependent specs (accumulated seed posts + Redis state; Search/Nearby/Global timelines, signup-FK, rate-limit counts) — and running it while a local `:backend:ktor:run` is alive exhausts the connection budget (memory `reference_full_gate_needs_fresh_db_containers`, verify-loop §D Known blockers). Use disposable containers:

```bash
docker run -d -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=nearyou_dev \
  -p 5440:5432 postgis/postgis:16-3.4
docker run -d -p 6390:6379 redis:7-alpine
DB_URL=jdbc:postgresql://localhost:5440/nearyou_dev DB_USER=main_app DB_PASSWORD=postgres DB_MIGRATOR_USER=postgres \
  REDIS_URL=redis://localhost:6390 \
  ./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test
# Flyway applies on first boot; mirrors ci.yml's service containers. rm the containers after.
```

CI runs the suites as `main_app`, the runtime role (#657): the bootstrap migrates as `DB_MIGRATOR_USER` (the owner) and gives `main_app` its login on a localhost DB, so main-module code under test runs with the runtime role's privileges and a missing V47 grant fails here. Without `DB_USER` the suites connect as `postgres`, which hides such a gap. Suites whose subject is the schema or the owner (migration smoke tests, realtime RLS, test-only DDL, the audit-log cleanup bypass, cleanups that delete from `deletion_log`) take migrator connections from `TestDb`; never move an app-code suite there to make a privilege failure pass — grant it in a migration.

(For local *manual* verification with a reachable dev DB rather than the full gate, `docker start nearyouid-dev-postgres nearyouid-dev-redis` is fine — memory `feedback_prefer_existing_dev_containers`. Only the multi-spec gate needs fresh containers.)

---

## 6. Stage definitions + lane-skip traps

- **pre-merge** — runs on the PR via `ci.yml`; required via `merge-gate`.
- **post-merge / staging** — `deploy-staging.yml` on push to `main`; the squash-merge is a one-way door that auto-deploys. The image builds with `-PincludeMobile=false`, so a Dockerfile/module break is invisible to the CI test lane and only fails here (trap #1 above). Pre-archive staging smoke (`/opsx:apply` step 7) is the mitigation.
- **Lane-skip traps:**
  - **docs-only diffs** (the `changes` job's `grep -vE '^(docs/|.*\.md$|\.gitignore$|LICENSE$)'`) set `code=false` → `lint`/`test`/`parity` skip while `merge-gate` still passes. A docs-tick commit mid-`/opsx:apply` therefore gets **zero test signal** — don't push a docs tick before the code commit's CI finishes (memory `feedback_ci_concurrency_cancel_in_progress`).
  - **force-push after rebase** orphans `github.event.before` → "bad object" → empty diff → `code=false` → heavy lanes skip even with real `.kt` changes. Fix with a tiny fast-forward re-poke commit (memory `feedback_ci_force_push_orphans_before`).
