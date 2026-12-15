# CLAUDE.md

Project context for Claude running in Claude Code or the `anthropics/claude-code-action` GitHub Action. Read this every session, then defer to the full docs for anything load-bearing.

## What this project is

**nearyou-id** — location-based social media MVP (Indonesia, 18+ only). Text posts with location, nearby discovery, 1:1 chat, freemium + Premium. Modular monolith on Kotlin Multiplatform. Solo-operator build; pre-launch.

## Mobile-first to full-demo: COMPLETE — now Balanced priority (as of 2026-06-14)

The backend is MVP-ready (19 Flyway migrations, ~60 OpenSpec capabilities, Detekt-enforced invariants; Phase 1 + Phase 2 shipped). Two priority phases are now **complete**: the 2026-05-12 mobile + admin **scaffolding** phase (all 10 scaffold changes — 5 mobile, 5 admin — merged) and the 2026-06-07 **mobile-first** phase (finish the mobile app to a full-demo state ahead of admin). The mobile-first flip trigger fired **2026-06-13** — the mobile demo loop is complete (the 5 critical-path picks #245–#249 + post-detail #159 + bottom-nav/notifications #162 squash-merged). **New direction (operator decision, 2026-06-14): Balanced — no single priority.** `/next-change` and new OpenSpec work pick the **highest-value item by judgment each cycle** across three live lanes — **admin** (resume remaining surfaces), **Phase 4 / premium** (premium / billing / image upload — the revenue loop), and **mobile follow-ups** (polish + deferred items) — surveying in-flight PRs first to dedup. **The three lanes are prioritization buckets, not layer boundaries** — a single user-facing capability may span lanes and MUST ship its full vertical slice (or declare deferred layers as explicit requirements) per [`docs/12-Integration-Contracts.md`](docs/12-Integration-Contracts.md); don't force-split a feature to fit one lane. No lane is privileged; backend hardening stays blocker-only (security invariant gap, pre-launch test requirement, or a dependency for active work).

**Direction (operator decision, 2026-10-03): feature-complete on staging BEFORE any production spend; Android-first release; iOS stays compile/link/test-green (a local iOS test run on a Mac before pushing a mobile diff, plus the manual `ios-test` workflow) and only the apple-paid lane (Sign in with Apple, APNs/NSE push, App Attest, App Store distribution) is deferred. During the staging push, per-change device verification is Android only: no iOS-simulator bring-up (operator decision, 2026-12-06). The `ios-test` lane left PR CI on 2026-12-10 (STG-42), so the local iOS test run is back as the PR-time iOS gate.** Canonical text: `openspec/project.md` § Mobile-First to Full-Demo Priority (leading block); rationale + cost arithmetic: [`dev/audits/2026-10-03-architecture-review/REPORT.md`](dev/audits/2026-10-03-architecture-review/REPORT.md) § 15–17. Classify work by "costs money / needs an external account", not by whether it sounds like ops.

**Current state (descriptive):**

- **Mobile (`:mobile:app`)** — real Compose Multiplatform app (Navigation 3 + Koin DI + Material 3 light/dark theme + `:shared:resources` CMP Resources); **full demo loop shipped**: sign-in → age gate → Nearby/Following/Global → post creation → post detail → like/reply → profile + follow → notifications → 1:1 chat → premium-gated search → settings (the 5 critical-path picks #245–#249 + post-detail #159 + bottom-nav/notifications #162). Remaining mobile work is follow-up polish, not demo-blocking (follower/following lists #298 and Sentry KMP #299 shipped in June 2026).
- **Admin (`backend/ktor/.../admin`)** — well past scaffold (schema V16, Argon2id + TOTP login, audit-log viewer, suspend/unban, report-queue triage + in-row resolution actions, rejected-identifiers viewer, block registry, privacy-flip monitor, dashboard #296, reserved-usernames #294, chat redaction #290, feature flags #297, appeal review, export/hard-delete queues, referral grants, username oversight, CSAM log, moderation-queue viewer, admin-account management, passkey sign-in + account security — 25 of 26 board frames shipped, 3 of them in part; only attestation review remains proposed; styled via `admin.css` since #226/#241, the last unstyled frame-specific classes closed by #585). **Active** under the balanced cadence. The full target surface (existing + planned) is frozen visually in the admin mockup board (`docs/11` § 3.6).

**Forward direction.** The mobile contracts in `docs/02-Product.md` / `docs/03-UX-Design.md` / `docs/04-Architecture.md` are the spec source for the remaining screens. The **canonical visual reference** is the mockup board set [`dev/mockups/`](dev/mockups/README.md) — every UI-affecting change (whatever the skill: `/next-change`, `/opsx:apply`, `mobile-ui-foundation`, …) MUST consult the matching frame before building: render the HTML (browser / preview panel / screenshot tool — agent's choice), generate the per-frame **measurement annex** for exact spacing/typography/tokens/animation (`dev/scripts/mockup-measure.sh <board> <frame-no>` — `dev/mockups/README.md` step 4; on-demand output, never committed), and translate to the surface's idioms — Compose Multiplatform per `docs/11` § 2.8 (mobile boards), **Pebble + HTMX + vendored CSS per `docs/11` § 3.6** (admin board `nearyou-admin-mockup.html`, 26 frames covering every admin feature, shipped + planned). On behavior conflicts, specs/docs win over mockups. The **priority section** — phase history (scaffold + mobile-first, both complete), the now-fired flip trigger (2026-06-13), and the current **Balanced** cadence across the admin / Phase 4-premium / mobile-follow-up lanes — lives at [`openspec/project.md`](openspec/project.md) § Mobile-First to Full-Demo Priority; read it and survey in-flight PRs before picking a lane.

## Canonical references

Start here, in priority order:

- [`openspec/project.md`](openspec/project.md) — tech stack, module structure, environments, **coding conventions + CI lint rules**, change delivery workflow, key architectural decisions.
- [`docs/11-Engineering-Standards.md`](docs/11-Engineering-Standards.md) — **architectural baseline + Definition of Done; MUST-read for every product change** (proposal + apply): mobile state/nav/data contracts, backend layering + JDBC/perf contracts, Pattern Registry (anti-patchwork rule), version currency policy.
- [`docs/12-Integration-Contracts.md`](docs/12-Integration-Contracts.md) — **cross-layer cohesion contract**: a user-facing capability ships its full backend+admin+mobile vertical slice, or declares each deferred layer as an explicit requirement. MUST-read for any multi-layer change.
- [`docs/13-Test-Matrix.md`](docs/13-Test-Matrix.md) — **test ground truth**: which test/check runs where (local / CI / staging) and at which stage, reconciled to `.github/workflows/`. The map skills follow for where/when to run tests.
- [`docs/00-README.md`](docs/00-README.md) — principles + cross-file reference map.
- [`docs/08-Roadmap-Risk.md`](docs/08-Roadmap-Risk.md) — phase ordering, risk register, open decisions. Many "should I do X?" answers live here.
- [`docs/05-Implementation.md`](docs/05-Implementation.md) — DB schemas, canonical SQL queries (Nearby / Following / Global timelines, block-action flow, rate-limit patterns), auth/session implementation, cache keys, feature flags.
- [`docs/04-Architecture.md`](docs/04-Architecture.md) — diagrams, module boundaries, deployment, observability, push, backup.
- [`docs/02-Product.md`](docs/02-Product.md) — feature specs (posts, timelines, social, chat, media, search, notifications).
- [`docs/06-Security-Privacy.md`](docs/06-Security-Privacy.md) — attestation, anti-spam, moderation, CSAM, UU PDP, age gate.
- [`openspec/specs/`](openspec/specs/) — authoritative specs for every shipped capability.
- [`openspec/changes/`](openspec/changes/) — in-flight changes (active + archive).

Before proposing non-trivial changes, skim the relevant doc. Many details (jitter math, token rotation, race-safe patterns, rate-limit layers) are load-bearing and not duplicated in CLAUDE.md.

## Critical invariants (don't violate these)

**Canonical for the 16 code-level invariants: [`openspec/project.md`](openspec/project.md) § "Coding Conventions & CI Lint Rules"** (each tied to a Detekt rule, allowlist mechanism, or schema CHECK). Read that section before editing code that might touch any of them. A 2026-05-07 audit found the list duplicated here verbatim (drift risk); it is now a pointer + summary, with `openspec/project.md` as the single canonical source.

The 16 cover (summary; for enforcement detail — Detekt rule names, allowlist regex, annotation syntax — read project.md):

- Shadow-ban safety (`visible_*` views, never raw `posts|users|...`)
- Block enforcement (bidirectional `user_blocks` NOT-IN join via `BlockExclusionJoinRule`)
- Spatial fuzzing (`display_location` only in non-admin paths)
- Client IP (`clientIp` request-context, never raw `X-Forwarded-For`)
- Rate-limit TTL (`computeTTLToNextReset(user_id)`, no hardcoded midnight math)
- Redis hash tags (`{scope:<value>}` for cluster-safe multi-key ops)
- Username + privacy-flag write allowlists (annotated comments required)
- Content length guards (post/reply 280, chat 2000)
- Admin sessions (`csrf_token_hash` mandatory; admin-user FKs `ON DELETE SET NULL`)
- Mobile strings via Compose Multiplatform Resources only
- Partial indexes: no `NOW()` in `WHERE`
- RLS changes: mandatory "JWT `sub` not in `public.users` → deny" test
- Secrets: values via `SecretResolver.resolve(<bare slot>)` (deploy `--set-secrets` binds the env var), or via `application.conf` `${?ENV}` for the boot-critical DB / RSA / Supabase-JWT secrets; `secretKey(env, name)` only names the `staging-*` slot, never fed to `resolve()`
- No vendor SDK import outside `:infra:*`

**Two CLAUDE.md-only invariants (canonical here, not in project.md)** — they govern how we author *content*, not code, so they live with the AI-session entry-point file:

- **Public repository posture**: source-available under [FSL-1.1-ALv2](LICENSE) — assume external readers in commits, comments, PR bodies, code identifiers. Slot names + GCP project IDs + service-account emails are non-sensitive (matches the existing "secrets in Secret Manager, slot names in source" pattern); never inline real secret values, customer PII, or speculative commercial strategy. When in doubt, surface to the user before committing.
- **Root README module list is auto-generated** from [`settings.gradle.kts`](settings.gradle.kts) + [`dev/module-descriptions.txt`](dev/module-descriptions.txt). When a change adds a module: (a) add a one-line description to `dev/module-descriptions.txt`, (b) run `dev/scripts/sync-readme.sh --write`. CI runs `--check` (warning-only) to surface drift. Full trigger table: `openspec/project.md` § Documentation Maintenance.

Drift-detection: a new code-level invariant goes to `openspec/project.md` first; update the 16-item summary above only if it warrants top-of-mind awareness every session. New content/posture-level invariants land in the "two CLAUDE.md-only" section here.

## Engineering judgment over context budget

**Always prioritize engineering judgment over context-budget concerns.** Between (a) doing the spec'd work fully and (b) cutting scope to save tokens, choose (a). Context pressure is a signal to surface — not a license to silently degrade quality.

Concretely:

- **Never skip spec'd test scenarios with engineering-sounding rationalizations** ("structurally enforced", "covered by smoke", "low coverage delta", "would couple to internals"). Valid observations, but NOT standalone justifications for dropping a spec'd scenario — they require explicit user buy-in first.
- **Never silently compress a deferred-work list** to fit a fading context window. If you're writing "deferred to follow-up" / "skipped" / "out of scope" for items that ARE in scope of the current change, stop.
- **If context is genuinely tight, say so directly**: state "I'm at ~N% context; doing X fully will burn the remaining budget" and ask whether to (i) split into a fresh-context follow-up session, (ii) drop X explicitly with user buy-in, or (iii) push through. Never pick (ii) silently.
- **Documented debt is still debt.** Deferred-but-real findings are tracked as **GitHub issues labeled `follow-up`** (the root `FOLLOW_UPS.md` file was retired 2026-06-09; its verified backlog migrated to issues [#173–#205](https://github.com/aditrioka/nearyou-id/issues?q=label%3Afollow-up)). Filing a `follow-up` issue does not absolve an unauthorized deferral — follow-up issues are for genuinely-out-of-scope discoveries, not cover. **Found-while rule (operator decision 2026-10-12; 13 of 94 open `follow-up` issues were review/preflight/found-while findings filed instead of fixed):** a defect/gap found during apply or burndown is fixed **in the same PR** when it is small — one file cluster, no migration, no new route/string contract, same layer — and reported in the PR body under a `## Also fixed` heading. A new `follow-up` issue is only for findings outside those bounds or needing operator/product input, and the issue MUST state the concrete reason it could not be fixed in-PR. (Deferrals inside a change need a named blocker category — [`docs/12`](docs/12-Integration-Contracts.md) §3.)
- **The default action is "ship the work."** When in doubt between deferring and doing, do.

This rule supersedes any apparent token-budget incentive and applies equally to the main session and spawned sub-agents. Why it exists: in the `health-check-endpoints` ship cycle, 7 of 9 deferred test items were rationalized post-hoc as engineering judgments when the actual constraint was context budget; the user caught it on review and codified this section. Future sessions MUST honor it.

## Delivery workflow

- **Branch naming**: OpenSpec features use the change name itself (kebab-case, no `-v<N>` suffix). Infra / tooling / CI / docs-only use `<area>/<slug>` (e.g., `ci/postgres-service`).
- **One PR carries the full OpenSpec lifecycle**: `/next-change` opens it with proposal commits (`docs(openspec): propose <change-name>`); `/opsx:apply` pushes feat commits to the **same branch** and retitles via `gh pr edit` (typically `feat(<area>): <what>`); `/opsx:archive` pushes the archive commit (move under `archive/` + spec sync) to the **same branch**; one squash-merge at end-of-lifecycle = ONE commit on `main` per change. Do NOT open new PRs per phase. Full lifecycle + the precedent-transition note (V5–V11 used the deprecated 3-PR shape; one-PR from PR #37 onwards): `openspec/project.md` § Change Delivery Workflow.
- **Start-of-change preflight** (`/opsx:preflight`): `/next-change` runs it at Phase B.5 (after scaffold, before handoff to `/opsx:apply`) to surface operator/human-required tasks (credentials, GCP provisioning, store/dashboard config, physical-device verify), cross-layer cohesion gaps ([`docs/12-Integration-Contracts.md`](docs/12-Integration-Contracts.md)), and unmapped test scenarios — delegated to the operator at proposal time, not discovered mid-apply as follow-ups. `/opsx:apply` re-checks the Preflight **Human-required tasks** block as a precondition before implementing dependent tasks.
- **PR title and body MUST stay current at every phase boundary** (proposal review complete → first feat commit → each section landing → archive complete) via `gh pr edit <pr> --title '...'` / `--body "$(cat <<'EOF' ... EOF)"`. The PR description is what reviewers see at squash-merge time — it must match the change NOW, not as first opened. `/opsx:apply` and `/opsx:archive` both have explicit PR-update steps; full prescription: `openspec/project.md` § "PR title and body MUST stay current at every phase boundary".
- **Never skip hooks** (`--no-verify`, `--no-gpg-sign`, etc.).
- **No force-push to `main`**. `--force-with-lease` on topic branches is fine.
- **Direct push to `main` is hook-blocked** — every change ships via feature branch + PR + squash-merge.
- **Pre-push verification**: before pushing a feat / fix / chore branch, run `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` locally. CI runs **both** lint frameworks; passing only `detekt` is insufficient (precedent: PRs #31 + #32 hit CI lint failures after skipping `ktlintCheck` locally). **This gate is not the whole of CI** — three checks run only in CI (the Dockerfile↔`settings.gradle.kts` module-copy guard, the admin static-asset SHA256SUMS integrity check, and the supabase-parity Flyway migrate), and iOS is not in PR CI at all. GitHub's macOS runners were too slow and capacity-starved for a required check (STG-42, 2026-12-10). On a Mac, run `./gradlew :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` locally before pushing a mobile diff. When no Mac is at hand, use the manual `ios-test` workflow (Actions → iOS test → Run workflow). For the full layer→environment→stage map + the CI-equivalent local recipe (fresh containers, the `!network` not `!database` tag), see [`docs/13-Test-Matrix.md`](docs/13-Test-Matrix.md).

## Reviewing a PR (when invoked as a reviewer)

When running as a code reviewer (via `anthropics/claude-code-action` on a pull-request event, or an `@claude review ...` comment):

1. **Start with the right lens** — identify the PR type from title/description:
   - `docs(openspec): propose <name>` → proposal review. Check `proposal.md` for a clear Why, `design.md` for trade-off rationale, `specs/**` for ADDED/MODIFIED/REMOVED headers + at least one `#### Scenario:` per requirement, `tasks.md` for `- [ ] X.Y` checkbox format. Run/recommend `openspec validate <name> --strict`. Flag scope creep, missing capability deltas, unstated assumptions.
   - `feat(<area>): <what> (V<N>)` → implementation PR. Verify the diff matches `openspec/changes/<name>/tasks.md`; all relevant tests added; Flyway SQL matches the spec verbatim (canonical query shapes matter); conformance to `docs/11-Engineering-Standards.md` (an undeclared second pattern for a Pattern-Registry concern is a **blocking** finding); for UI-affecting changes, manual-verification evidence present in the PR body (docs/11 §5 DoD).
   - `chore(openspec): archive <name>` → verify `openspec/specs/**` updated and `openspec/changes/<name>/` moved under `archive/`.
   - Anything else (`ci:`, `fix:`, non-OpenSpec `docs:`) → standard review; correctness + the critical invariants above.
2. **Check the critical invariants** on every non-trivial diff. Cite violations explicitly — name the rule, link the convention.
3. **Respect the decision layer.** Things that look like bugs are often deliberate (e.g., the reply counter not applying viewer-block exclusion — a documented privacy tradeoff in the `post-likes-v7` + `post-replies-v8` specs). Before flagging, grep `openspec/specs/` and `docs/` for the topic.
4. **Don't nitpick what lint handles** (formatting, unused imports, `RawFromPostsRule`, `BlockExclusionJoinRule`, …). Focus on what a linter can't see: spec mismatches, subtle race conditions, missed invariants, architectural drift.
5. **Severity discipline.** "bug"/"critical" = actual incorrectness only; "suggestion" = style/alternatives; "question" = uncertain intent. Don't pad reviews with optional improvements when the change is correct.
6. **Output format**: structured, scannable. Cite OpenSpec findings by `### Requirement:` header; implementation findings by file:line. Use GitHub suggestion blocks (```` ```suggestion ````) where a concrete one-line fix exists.
7. **Self-authored PR? Spawn sub-agent(s) for an independent review pass.** When this session both wrote AND reviews the PR, in-session bias is real — you skim past your own stale references, missed allowlist entries, and spec/code drift because you remember the *intent*. For non-trivial PRs (anything beyond a one-line typo fix), invoke the `general-purpose` sub-agent with explicit pointers (PR URLs, context files, this playbook) and ask for a structured report under 600 words. Sub-agent findings are input to the review, not the review itself — you own severity calls. Precedent: in the global-timeline ship cycle, sub-agent review caught 2 stale follow-up references + a spec-scenario wording bug the author missed in self-review.
   **Lens count by change type (calibrated 2026-10-12, architecture review BARU-18).** **Four lenses** only when the change adds a Flyway migration OR touches a security invariant (the 16 in `openspec/project.md`, or an auth / RLS / rate-limit / secret / encryption / attestation / moderation path; unsure = touched): general / security-and-invariant / OpenSpec format-and-correctness (code-correctness at apply time) / test-coverage — each lens catches findings the others miss. **One general lens** for every other change. **Hard cap: at most 2 review sub-agents in flight at once** — a four-lens review runs as two waves of two (6 parallel agents hit the account session limit twice, PR #505). Optionally one round-2 regression-scan sub-agent for orphan/stale refs the round-1 sweep missed. Severity-cap stays 2 iteration rounds. The PR body carries `Review findings applied: <applied>/<total> (blocking <a>/<b>) — lenses: <list>` so the gate's value is measurable (canonical: `openspec/project.md` § Review channels). Precedent: PR [#37](https://github.com/aditrioka/nearyou-id/pull/37) (`like-rate-limit`) — round 1's security lens caught 5 hardening items the general lens didn't, test-coverage caught 3 missing-scenario bugs the security lens didn't; round 2's regression scan surfaced 6 stale references.
8. **Reconcile proposals against canonical docs.** For any `docs(openspec): propose` PR: for every claim about schema (new columns/tables/CHECKs), algorithms (fallback ladders, rate-limit formulas, trigger bodies), or domain rules — find the canonical source (the specific `docs/<file>` or `openspec/specs/<capability>` section it cites or should cite) and verify exact alignment. Divergence without an explicit "amend docs" statement in `proposal.md` gets flagged. Post-merge divergence has happened before (PRs [#18](https://github.com/aditrioka/nearyou-id/pull/18)/[#19](https://github.com/aditrioka/nearyou-id/pull/19), the `global-timeline` reconciliation incident + skill/CLAUDE.md fix; [#24](https://github.com/aditrioka/nearyou-id/pull/24), the v10 notifications `body_data` catalog amendment) — reviewers are the last line of defense. When unsure, flag "does proposal match docs §X?" as a `question` — docs are canonical until proven otherwise.

## When NOT to use OpenSpec

Infra / tooling / CI / docs-only changes go through regular PRs. OpenSpec is for spec-driven product changes — capability + behavior + WHEN/THEN scenarios. Detekt rules, CI config, `build-logic/`, ops docs, READMEs: regular PR, regular commit prefix.

## Cloud session parity (cloud sandbox)

A cloud session is made to behave like a local one by two layers (full runbook, the paste-in setup script, and the parity table per layer: [`dev/docs/cloud-environment.md`](dev/docs/cloud-environment.md)):

- **Environment setup script** (entered once in the claude.ai/code environment settings, snapshotted): runs [`scripts/setup_cloud_env.sh`](scripts/setup_cloud_env.sh). It installs PostGIS, oathtool, JDK 17, the Android SDK, the Google Cloud SDK, the CI-parity Docker images, the OpenSpec CLI, a migrated Postgres cluster and a warm Gradle cache.
- **SessionStart hook** (the only hook in [`.claude/settings.json`](.claude/settings.json)): [`scripts/session_start.sh`](scripts/session_start.sh). Cloud only: starts Postgres :5433 + Redis :6379 + `dockerd`, generates `dev/.env` ([`scripts/setup_dev_env.sh`](scripts/setup_dev_env.sh), `KTOR_ENV=test`, throwaway secrets), and exports `JAVA_HOME`/`ANDROID_HOME`/`DB_*`. Local: OpenSpec + banner + health checks only, never provisions. Hooks in one group run in parallel, so keep new session-start steps inside this script instead of adding hook entries.
- **Not closable in the cloud:** iOS (needs macOS; use `claude remote-control` on a Mac), and device runs reach only `api-staging`, not the sandbox backend.

## Android build & test (cloud sandbox)

The Claude Code web/cloud sandbox is a headless Linux VM (no KVM/GPU), so it builds the mobile APK and dispatches instrumented tests to a **device farm** — it never runs a local emulator. Toolchain provisioning + dispatch live in [`scripts/`](scripts/) (all idempotent; full runbook + UI-only steps in [`ENVIRONMENT_SETUP_CHECKLIST.md`](ENVIRONMENT_SETUP_CHECKLIST.md)):

> **Mobile-test routing rule (always-on):** to run / verify the mobile app, call **`scripts/test_android.sh`** (instrumented) or **`scripts/run_on_device.sh`** (see-it-run Robo) — NOT `gradlew connected…` / `gcloud firebase test` directly. They auto-route via [`scripts/_testing_context.sh`](scripts/_testing_context.sh): **local session → emulator/connected device; cloud sandbox → Firebase Test Lab.** Detection is capability-first (an attached adb device wins) + cloud-**container** markers (`CLAUDE_CODE_CONTAINER_ID` / `CLAUDE_CODE_REMOTE_ENVIRONMENT_TYPE`); it deliberately does NOT key on `CLAUDE_CODE_REMOTE` / `IS_SANDBOX` (those can be set locally by `claude --remote-control` / `--sandbox`). Override with `FARM=` or `FORCE_TESTING_CONTEXT=`. The `SessionStart` hook prints the active context every session.

- **One-time / per-cache setup**: `scripts/setup_android.sh` — installs JDK 17, Android cmdline-tools, `platform-tools`, `platforms;android-35|36`, `build-tools;35.0.0|36.0.0` (36 = the repo's `compileSdk`), accepts licenses, and persists `JAVA_HOME` / `ANDROID_HOME` / `PATH` to `$CLAUDE_ENV_FILE`. Deliberately installs **no** `emulator` / `system-images` (useless headless). Gradle's compile toolchain stays `jvmToolchain(21)`, auto-detected from the pre-installed JDK 21.
- **Health check**: `scripts/verify_env.sh` — asserts `java`, `sdkmanager`, `adb`, `gradlew` + required SDK components; non-zero on any miss. Run by the `SessionStart` hook ([`scripts/session_start.sh`](scripts/session_start.sh)), so every session reports env health up front.
- **Build an APK locally**: `./gradlew :mobile:app:assembleStagingDebug` (device-farm flavor = **`staging`**: real `api-staging.nearyou.id`, side-by-side install, real staging OAuth client). Instrumented-test APK: `…:assembleStagingDebugAndroidTest`.
- **See a change running on a REAL device** (the vibe-code-from-your-phone loop): `scripts/run_on_device.sh` — builds the APK + does a Firebase Test Lab **Robo run** (auto UI-crawl, no test code) on a real Pixel and downloads the screenshots/video to `dev/device-runs/<ts>/` so the agent can send them back. Needs the Firebase creds below.
- **Run instrumented tests**: `scripts/test_android.sh` is the context-aware wrapper (see the routing rule above) — local+device → `connectedAndroidTest`; cloud → farm; local+no-device → guidance to start an emulator. Direct entry points: `scripts/test_firebase.sh` (Firebase Test Lab; needs `GCP_SA_KEY_JSON` or `GOOGLE_APPLICATION_CREDENTIALS` + `FIREBASE_PROJECT_ID`) or `scripts/test_browserstack.sh` (BrowserStack App Automate; needs `BROWSERSTACK_USERNAME` + `BROWSERSTACK_ACCESS_KEY`). Credentials are env-var-only — never hard-coded.
- **Non-UI / Robolectric unit tests** still run on the JVM with no farm: `./gradlew :mobile:app:testStagingDebugUnitTest`.
- **Firebase Test Lab is the recommended device farm** (free tier for iteration, pay-per-use, same GCP/IAM as the rest of the stack — project `nearyou-staging`); BrowserStack is the optional fallback. One-time operator setup is a single command: `dev/scripts/provision-test-lab-sa.sh`. Full setup + cost: [`dev/docs/device-farm.md`](dev/docs/device-farm.md).
- **CI device runs**: `.github/workflows/device-run.yml` auto-builds + Robo-runs every `mobile/**` / `shared/**` PR on a real device and posts the screenshots/console link as a PR comment. It runs once per PR, when the PR opens non-draft or leaves draft, not on every push. A PR that stays draft gets device evidence only from the `device-run` label: add it on the final head, and remove and re-add it to run again. Marking a PR ready runs it by itself, so don't also add the label then. Opt out with the `skip-device-run` label. Needs the `GCP_TESTLAB_SA_KEY` repo secret (falls back to `GCP_SA_KEY`). Robo stops at the Google Sign-In account picker, so screens behind sign-in get device evidence from `.github/workflows/instrumented-test.yml` instead (the `src/androidInstrumentedTest` smokes, same secret + opt-out label).

## OpenSpec CLI (cloud sandbox)

The OpenSpec CLI that the `/next-change`, `/opsx:apply`, and `/opsx:archive` skills drive (`openspec new|validate|archive|list|status|instructions …`) is **auto-provisioned** in the cloud sandbox — you do NOT need to scaffold/validate/archive by hand. The canonical package is **`@fission-ai/openspec`** (pinned in [`scripts/setup_openspec.sh`](scripts/setup_openspec.sh)); the public `openspec` npm name is a dead v0.0.0 squat (that squat is why a bare `npx openspec` fails with "could not determine executable to run").

- **Provisioning**: the `SessionStart` hook ([`scripts/session_start.sh`](scripts/session_start.sh)) runs `scripts/setup_openspec.sh` every session. The container is ephemeral (global npm installs don't survive a reclaim) and the install is small + idempotent (~4 s, no-ops when the pinned version is already present), so it self-heals each session. Run it by hand any time with `bash scripts/setup_openspec.sh`.
- **Verify / use**: `openspec --version`; `openspec validate <name> --strict` (changes) / `openspec validate <spec> --type spec --strict`; `openspec list [--specs]`. Telemetry is opted out (`OPENSPEC_TELEMETRY=0`, persisted to `$CLAUDE_ENV_FILE`).
- The repo's `openspec/` layout (specs/ + changes/ + `.openspec.yaml` `schema: spec-driven`) works with the CLI **as-is** — no `openspec init` is needed.

## Environments (summary)

- `dev` — local, Supabase CLI + Docker Compose (Ktor + Redis).
- `staging` — Cloud Run + Supabase Free + Upstash Free + RevenueCat sandbox. `*-staging.nearyou.id` subdomains. Synthetic data only.
- `production` — full-spec. `api|admin|img.nearyou.id`. Not live until Pre-Launch.

Secrets are env-namespaced in GCP Secret Manager (`staging-*` vs unprefixed prod). Mobile uses Android flavors / iOS xcconfig schemes.
