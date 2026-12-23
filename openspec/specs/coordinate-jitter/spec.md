# coordinate-jitter Specification

## Purpose

The coordinate-jitter capability defines how a post gets its `display_location` (the shown position). Posts by one author from one place share one: a new post takes over the author's oldest stored `display_location` within 750 m of its `actual_location`. A new place gets a deterministic HMAC-SHA256 shift of 50–500 m, derived from the post id and `JITTER_SECRET` and non-reversible without that secret. The canonical implementation of the shift lives in the `:shared:distance` Kotlin Multiplatform module so backend and mobile consume the same math, and the `actual_location`-vs-`display_location` separation is enforced by the `CoordinateJitterRule` Detekt rule.
## Requirements
### Requirement: JitterEngine lives in :shared:distance

A Kotlin Multiplatform Gradle module `:shared:distance` SHALL exist with a `commonMain` source set containing `JitterEngine.offsetByBearing(actualLatLng: LatLng, postId: Uuid, secret: ByteArray): LatLng`. The module MUST NOT depend on vendor SDKs (Ktor, Ktor client, Koin, Supabase). Backend code importing `JitterEngine` MUST depend on `:shared:distance` via Gradle rather than reimplementing the math.

#### Scenario: Module is KMP
- **WHEN** reading `shared/distance/build.gradle.kts`
- **THEN** the file applies the `kotlin("multiplatform")` plugin AND declares a `commonMain` source set

#### Scenario: Backend depends on :shared:distance
- **WHEN** reading `backend/ktor/build.gradle.kts`
- **THEN** `dependencies { ... }` contains an entry referencing `:shared:distance`

### Requirement: HMAC derivation per docs/05

`JitterEngine.offsetByBearing` SHALL derive `bearing_radians` and `distance_meters` from `hmac = HMAC-SHA256(secret, postId.toBytes())` exactly as:
- `bearing_radians = bigEndianUint32(hmac, 0) / 2^32 * 2 * PI`
- `distance_meters = 50.0 + bigEndianUint32(hmac, 4) / 2^32 * 450.0`

The output LatLng MUST be the great-circle offset of the input LatLng by `(bearing_radians, distance_meters)` on a sphere with the mean Earth radius (6,371,008.8 m).

#### Scenario: Distance within 50-500m band
- **WHEN** `JitterEngine.offsetByBearing(actual, postId, secret)` is called for any 1000 random `postId` values with a fixed `actual` and `secret`
- **THEN** the great-circle distance between the result and `actual` is in `[50.0, 500.0]` meters for every call

### Requirement: Determinism

The function SHALL be a pure deterministic computation. Repeated calls with the same `(actual, postId, secret)` MUST return byte-identical `LatLng` results.

#### Scenario: Same inputs same output
- **WHEN** `offsetByBearing` is called twice with the same `(actual, postId, secret)`
- **THEN** both calls return `LatLng` values whose latitude and longitude components are bit-for-bit identical

### Requirement: Secret sensitivity

Given the same `(actual, postId)` but two different `secret` values, the function SHALL produce two different `LatLng` results (i.e., the output's bits depend on the secret).

#### Scenario: Different secret different output
- **WHEN** `offsetByBearing(actual, postId, secretA)` and `offsetByBearing(actual, postId, secretB)` are evaluated with `secretA != secretB`
- **THEN** the two returned `LatLng` values are not equal

### Requirement: Non-reversibility without the secret

Without knowledge of `secret`, there SHALL be no feasible algorithm in this codebase that recovers `actual` from `(displayLocation, postId)`. The design documents the reliance on HMAC-SHA256's preimage-resistance and keeps `secret` out of all non-backend code.

#### Scenario: Secret not in client-facing paths
- **WHEN** searching `mobile/**`, `shared/**`, and non-admin backend repositories for `JITTER_SECRET` or the secret bytes
- **THEN** no hit is found outside `backend/ktor/.../post/` (the HMAC call site), `:shared:distance` test fixtures, and secret-resolution code

### Requirement: JITTER_SECRET resolution via SecretResolver

The backend SHALL resolve the HMAC key via `secrets.resolve("jitter-secret")` (the bare slot name) through the existing `SecretResolver` chain, consistent with `invite-code-secret`. The secret comes from the `JITTER_SECRET` environment variable (hyphen-to-underscore normalized; tests may set the same-named JVM system property) in every env; the staging deploy binds it from the `staging-jitter-secret` Secret Manager slot via `--set-secrets`, and the slot is never composed via `secretKey(env, ...)` inside `resolve()`. The secret MUST be 32 bytes (base64-decoded) to match the HMAC-SHA256 key size convention.

#### Scenario: Env var resolution
- **WHEN** `SecretResolver.resolve("jitter-secret")` is invoked with `KTOR_ENV=dev` and `JITTER_SECRET=<base64 32 bytes>`
- **THEN** the returned bytes decode to exactly 32 bytes

#### Scenario: Missing secret fails fast
- **WHEN** the server starts with `JITTER_SECRET` unset
- **THEN** server startup fails with an error message identifying the missing secret key

### Requirement: Onward audit dependency from Phase 2

No behavior of `JitterEngine` or `JITTER_SECRET` resolution changes in this capability. The `nearby-timeline` endpoint introduced by this change is the first read path that surfaces data derived from `display_location` to clients, and is therefore the first end-to-end path against which the Phase 2 audit (item 15 in `docs/08-Roadmap-Risk.md` — verifying that `actual_location` never leaks via any read response) MUST be run.

#### Scenario: actual_location absent from nearby response
- **WHEN** an end-to-end test issues `GET /api/v1/timeline/nearby` for a known viewer + known posts AND inspects the JSON response
- **THEN** no field name is `actual_location` AND no value matches the post's known `actual_location` lat/lng (the only location data are `city_name` and the rounded `distanceM`, which is measured to a position derived from `display_location`)

#### Scenario: Phase 2 audit precondition documented
- **WHEN** reading `docs/08-Roadmap-Risk.md` Phase 2 item 15 after this change archives
- **THEN** the entry references `nearby-timeline` as the read path the audit is to be run against

### Requirement: CoordinateJitterRule fences `actual_location` reads in Kotlin source

The repo SHALL ship a custom Detekt rule `CoordinateJitterRule` under `lint/detekt-rules/src/main/kotlin/id/nearyou/lint/detekt/` that fires on any Kotlin string-literal (`KtStringTemplateExpression`) whose source text contains `\bactual_location\b` (case-insensitive), unless the containing file is allowlisted or the enclosing declaration is annotated `@AllowActualLocationRead("<reason>")`.

The rule MUST be registered in `NearYouRuleSetProvider` so that `./gradlew detekt` picks it up without additional plugin configuration.

#### Scenario: Non-allowed file with `FROM posts ... actual_location` fires
- **WHEN** a Kotlin file outside the admin module / post write-path / test tree contains a string literal like `"SELECT id FROM posts WHERE actual_location IS NOT NULL"`
- **THEN** `CoordinateJitterRule` reports a code smell on that literal

#### Scenario: Rule registered via NearYouRuleSetProvider
- **WHEN** reading `NearYouRuleSetProvider.instance(config)`
- **THEN** the returned `RuleSet` includes an instance of `CoordinateJitterRule`

### Requirement: Allowlist covers the three legitimate readers

The rule SHALL NOT fire in any of these allowed contexts:

1. **Admin module**: files whose `virtualFilePath` contains `/app/admin/` OR whose package is `id.nearyou.app.admin` (or a sub-package thereof). The admin module has full coordinate access by design.
2. **Test fixtures**: files whose `virtualFilePath` contains `/src/test/`. Tests seed data via raw SQL INSERT statements that legitimately reference `actual_location` as a column name.
3. **Post write-path repositories**: files whose basename starts with any of `JdbcPostRepository`, `CreatePostService`, `PostOwnContent`. These are the sanctioned INSERT-into-posts paths. Also allows the V9 `Report*` point-lookup existence-check files per the same pattern `RawFromPostsRule` uses for the moderation module.

All three allowlist gates MUST support the detekt-test `lint(String)` synthetic-file harness via package-FQN fallback (mirror the approach in `BlockExclusionJoinRule.isAllowedPath`).

#### Scenario: Admin-module file passes
- **WHEN** a file with package `id.nearyou.app.admin.tools` contains `"SELECT actual_location FROM posts"`
- **THEN** the rule does NOT fire

#### Scenario: Test file passes
- **WHEN** a file under `.../src/test/kotlin/.../*.kt` contains `"INSERT INTO posts (..., actual_location, ...)"`
- **THEN** the rule does NOT fire

#### Scenario: JdbcPostRepository passes
- **WHEN** a file named `JdbcPostRepository.kt` (any package) contains `"INSERT INTO posts (id, author_id, content, display_location, actual_location, ...)"`
- **THEN** the rule does NOT fire

#### Scenario: Synthetic non-allowed file fires
- **WHEN** a file with package `id.nearyou.app.timeline` (not admin, not post write-path) contains `"SELECT actual_location FROM posts"`
- **THEN** the rule fires once

### Requirement: `@AllowActualLocationRead` annotation bypasses the rule

Any Kotlin declaration (class, function, property) annotated `@AllowActualLocationRead("<reason>")` — including a containing ancestor declaration — SHALL exempt string literals inside that declaration from the rule. The annotation short-name check mirrors `@AllowRawPostsRead` / `@AllowMissingBlockJoin`.

The annotation class itself need not be defined in production code for the rule to work — the rule matches by short-name. Callers define the annotation at the use site or import it from any shared location.

#### Scenario: Annotation on function suppresses
- **WHEN** a function annotated `@AllowActualLocationRead("admin debug tool")` contains `"SELECT actual_location FROM posts"`
- **THEN** the rule does NOT fire on that literal

#### Scenario: Annotation on enclosing class suppresses
- **WHEN** a class annotated `@AllowActualLocationRead("admin geo audit")` contains a method with `"WHERE actual_location IS NULL"`
- **THEN** the rule does NOT fire on that literal

### Requirement: Detekt test coverage

`lint/detekt-rules/src/test/kotlin/id/nearyou/lint/detekt/CoordinateJitterLintTest.kt` SHALL cover, at minimum:
1. Positive-fail: `SELECT actual_location FROM posts` in a non-allowed file fires.
2. Positive-pass: admin-module package exempt.
3. Positive-pass: file under `/src/test/` exempt.
4. Positive-pass: `JdbcPostRepository`-prefixed file exempt (via `writeKtFile` helper — same pattern as the `PostOwnContent` fixture in `BlockExclusionJoinLintTest`).
5. Positive-pass: `@AllowActualLocationRead("reason")` on the function suppresses.
6. Positive-pass: annotation on the enclosing class suppresses.
7. Positive-fail (false-positive-by-design): the rule is a simple regex on `\bactual_location\b`, so a user-facing Kotlin string literal that mentions the column name in prose (e.g., `"The actual_location field is hidden from non-admin users"`) DOES fire. Test documents the tolerance + points at the `@AllowActualLocationRead` annotation as the escape hatch for legitimate non-SQL uses.
8. Positive-pass: Kotlin migration smoke test (test file) that INSERTs into `posts (actual_location)` does NOT fire.
9. Positive-fail: multi-line string concatenation spanning `actual_location` across two `+`-joined literals fires exactly once (leftmost literal reports, de-duplicated).
10. Positive-fail: INSERT-only fixture outside the write-path allowlist fires (the rule doesn't distinguish read/write; path allowlist is the only sanctioned escape).

#### Scenario: Test class exists and passes
- **WHEN** running `./gradlew :lint:detekt-rules:test`
- **THEN** `CoordinateJitterLintTest` is discovered AND every scenario above corresponds to at least one test case AND all cases pass

### Requirement: Detekt run against the backend codebase remains green

As of this change, `./gradlew detekt` SHALL pass on the backend + infra + lint modules. Every existing `actual_location` usage MUST fall within the allowlist (admin / test / post-write-path / annotation) — no net-new compliance work required. If a call site is discovered that falls outside the allowlist, the change is considered BLOCKED and the rule's allowlist or an `@AllowActualLocationRead` bypass MUST be added in the same PR.

#### Scenario: Detekt green post-merge
- **WHEN** running `./gradlew detekt` after this change merges
- **THEN** the command exits 0 with no `CoordinateJitterRule` findings

### Requirement: posts_set_city_tg trigger is a sanctioned DB-side reader of actual_location

The `posts_set_city_tg` BEFORE INSERT trigger (see `region-polygons` capability) reads `NEW.actual_location` to perform a polygon-containment reverse-geocode against `admin_regions`. This SHALL be recognized as a sanctioned use of `actual_location` alongside the pre-existing admin-module path, and the sanction MUST be scoped by the following invariants:

1. **DB-side only** — the read happens in PL/pgSQL inside the trigger function. No application code gains access to `actual_location` through this path.
2. **Write-path only** — the trigger fires on INSERT, not on SELECT. Read paths still MUST NOT touch `actual_location` in any non-admin code.
3. **No client-facing projection** — the trigger writes `city_name` (a string) and `city_match_type` (a short provenance tag: `'strict'` / `'buffered_10m'` / `'fuzzy_match'` / NULL). Neither value reveals coordinates. No `actual_location`-derived latitude, longitude, or geometry representation is stored outside `posts.actual_location` itself. `city_match_type` is admin/internal only and is never projected into client-facing responses.

Read paths that surface posts to clients (Nearby, Following, Global timelines, post-detail endpoints) SHALL NOT return coordinates, and the Nearby distance and radius filter MUST use only `display_location` (the fuzzed coordinate) or a position derived from it (`nearby-timeline`). The existence of the trigger MUST NOT be interpreted as a broadening of the read-path rule.

#### Scenario: Trigger body uses NEW.actual_location
- **WHEN** reading the function definition of `posts_set_city_fn` via `pg_get_functiondef`
- **THEN** the body contains `NEW.actual_location` AND does NOT contain `NEW.display_location`

#### Scenario: No application-side read of actual_location on the create path
- **WHEN** grepping `backend/ktor/src/main/kotlin/id/nearyou/app/post/` for `actual_location`
- **THEN** occurrences are confined to the write path (INSERT column list, repository SQL) and do NOT include any SELECT that projects `actual_location` into application memory on the create path

### Requirement: Reverse-geocode uses actual_location per product spec

The polygon-containment subquery executed by `posts_set_city_tg` MUST use `actual_location`, not `display_location`. This matches `docs/02-Product.md` § "Polygon-Based Reverse Geocoding" which states: *"Queries use `actual_location` (not `display_location`, since accuracy matters for administrative boundaries)."* The rationale is that the shown position can be up to 750 m away, across a kotamadya-scale boundary; using `display_location` would mis-label many Jakarta posts.

The same rule applies transitively to the optional backfill job (see `region-polygons` capability): if the backfill is implemented, it MUST read `actual_location`, not `display_location`.

#### Scenario: Trigger uses actual_location
- **WHEN** reading the function body of `posts_set_city_fn`
- **THEN** the polygon-containment call is `ST_Contains(geom::geometry, NEW.actual_location::geometry)` (NOT `display_location`)

#### Scenario: Backfill uses actual_location (if implemented)
- **WHEN** the optional `BackfillPostCityJob` SQL or any equivalent SQL migration is authored
- **THEN** it references `p.actual_location` (NOT `p.display_location`) as the point argument to `ST_Contains`

### Requirement: :shared:distance is consumable by the mobile Kotlin Multiplatform targets

The `:shared:distance` module SHALL declare the Kotlin Multiplatform targets `androidTarget()`, `iosArm64()`, and `iosSimulatorArm64()` in addition to the existing `jvm()` target, so that `:mobile:app` (whose targets are android + iosArm64 + iosSimulatorArm64) can consume the module's `commonMain` API (`DistanceRenderer.render`, `LatLng`). The existing `commonMain` source set — including `JitterEngine.offsetByBearing`, `UuidV7`, and the `Crypto.kt` `expect fun hmacSha256` / `expect fun unixMillis` declarations — MUST remain in `commonMain` (per the existing § "JitterEngine lives in :shared:distance" requirement); adding the mobile targets MUST NOT move that code out of `commonMain`.

Each newly-added target SHALL provide the `actual` implementations the `commonMain` `expect`s require:
- `androidMain` SHALL implement `actual fun hmacSha256` via `javax.crypto.Mac` ("HmacSHA256") and `actual fun unixMillis` via `System.currentTimeMillis()` (Android is JVM-based; the implementation is equivalent to the shipped `jvmMain` actual).
- `iosMain` SHALL implement `actual fun hmacSha256` via CommonCrypto `CCHmac(kCCHmacAlgSHA256, …)` (the `platform.CoreCrypto` Kotlin/Native binding, using `usePinned` for the key, message, and 32-byte digest buffers) and `actual fun unixMillis` via the Foundation `NSDate` epoch.

The module MUST still NOT add a third-party crypto/library dependency to `gradle/libs.versions.toml` for this — the Android actual uses the JDK (`javax.crypto`) and the iOS actual uses the platform CommonCrypto + Foundation APIs.

#### Scenario: build.gradle declares the mobile targets
- **WHEN** reading `shared/distance/build.gradle.kts`
- **THEN** the `kotlin { ... }` block declares `androidTarget()`, `iosArm64()`, AND `iosSimulatorArm64()` in addition to `jvm()`

#### Scenario: Mobile-target actuals exist for the commonMain expects
- **WHEN** inspecting the `androidMain` and `iosMain` source sets of `:shared:distance`
- **THEN** `androidMain` declares `actual fun hmacSha256` (javax.crypto) AND `actual fun unixMillis` AND `iosMain` declares `actual fun hmacSha256` (CommonCrypto `CCHmac` / `kCCHmacAlgSHA256`) AND `actual fun unixMillis` (Foundation epoch)

#### Scenario: :mobile:app depends on :shared:distance
- **WHEN** reading `mobile/app/build.gradle.kts`
- **THEN** the `commonMain` dependencies include `implementation(projects.shared.distance)` (so `DistanceRenderer.render` + `LatLng` are consumable on android + iOS)

#### Scenario: JitterEngine and crypto expects remain in commonMain
- **WHEN** inspecting `:shared:distance` `commonMain`
- **THEN** `JitterEngine.offsetByBearing`, `UuidV7`, and the `Crypto.kt` `expect fun hmacSha256` / `expect fun unixMillis` are still declared in `commonMain` (not moved to `jvmMain`); the existing § "JitterEngine lives in :shared:distance" requirement continues to hold

### Requirement: Cross-platform HMAC actuals are byte-identical, verified by a Native-executable known-answer test

The Android and iOS `hmacSha256` actuals SHALL produce byte-identical output to the JVM actual for the same `(key, msg)` inputs. A `commonTest` known-answer test SHALL assert `hmacSha256(knownKey, knownMsg)` equals a fixed expected 32-byte digest pinned to a **published RFC 4231 HMAC-SHA-256 test vector** (an external oracle — e.g., RFC 4231 Test Case 2: key = ASCII `"Jefe"`, data = ASCII `"what do ya want for nothing?"`, expected digest `5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843`), so all three actuals are checked against a known-correct value rather than merely agreeing with each other.

The known-answer test MUST be written with **`kotlin.test`** (`@Test` + `assertContentEquals`/`assertEquals`), NOT Kotest — the existing `:shared:distance` tests are Kotest `StringSpec`s run via the JUnit5 platform (`useJUnitPlatform()`), which executes ONLY on JVM/Android; a Kotest `commonTest` compiles for the Kotlin/Native targets but never runs there. `kotlin.test` `@Test` (already a `commonTest` dependency) IS executed by the Kotlin/Native test runner, so the iOS actual is genuinely exercised. The CI/local verification command MUST include `:shared:distance:iosSimulatorArm64Test` (and `:shared:distance:testDebugUnitTest` for Android), NOT only `:shared:distance:build` (which compiles but does not run Native tests).

#### Scenario: HMAC known-answer test is kotlin.test and runs on Native
- **WHEN** inspecting `:shared:distance` `commonTest`
- **THEN** a `kotlin.test` `@Test` (NOT a Kotest `StringSpec`) asserts `hmacSha256(<RFC 4231 key bytes>, <RFC 4231 message bytes>)` equals the published RFC 4231 expected 32-byte digest

#### Scenario: iOS test target actually executes the known-answer test
- **WHEN** running `./gradlew :shared:distance:iosSimulatorArm64Test`
- **THEN** the HMAC known-answer test is discovered and executed on the iOS simulator target (verifying the CommonCrypto `CCHmac` actual against the RFC 4231 vector), AND the verification command set is `:shared:distance:iosSimulatorArm64Test` + `:shared:distance:testDebugUnitTest` (NOT merely `:shared:distance:build`)

#### Scenario: JITTER_SECRET still absent from client-facing paths
- **WHEN** searching `mobile/**` and `shared/**` (excluding test fixtures) for `JITTER_SECRET` or hardcoded secret bytes
- **THEN** no hit is found — only the jitter *algorithm* (`JitterEngine` + the HMAC primitive) is compiled for the mobile targets; the secret is never embedded in client code (consistent with the existing § "Non-reversibility without the secret" requirement, which fences the secret, not the math)

### Requirement: Posts by one author from one place share a shown position

When a post is created, the system SHALL look for the oldest stored post (`created_at`, then `id`) of the same author whose `display_location` is at most 750 m from the position in the create request. The place is known if there is such a post, and new if there is not.

- **Known place.** The new post SHALL store exactly the same `display_location`.
- **New place.** `display_location` SHALL be calculated by `JitterEngine.offsetByBearing` from the position and the id of the new post.
- **Limit.** A post's `display_location` SHALL be at most 750 m from its `actual_location`.
- **Which rows count.** Every stored post of the author SHALL count, soft-deleted and auto-hidden posts included. Posts of other authors SHALL NOT count.
- **What is read.** The lookup SHALL use `display_location` only. It MUST NOT read `actual_location`.
- **Order.** The lookup SHALL run after the moderator's `Verdict.Reject` short-circuit and before the per-area density gate. The gate SHALL use the position that the post stores.
- **Failure.** If the lookup fails or takes longer than 5 seconds, no post SHALL be created. The response SHALL be the normal server error: HTTP 500 with `error.code = "internal_error"`. Neither that response nor the error log SHALL contain the position.
- **Two posts at the same moment.** Both MAY be treated as a new place. Later posts from there then use the older of the two.

A post's `display_location` SHALL NOT change after the post is created, by later posts or by an edit.

#### Scenario: Same place, same shown position
- **GIVEN** an author has no posts
- **WHEN** the author creates three posts at one position
- **THEN** the three rows store the same `display_location`

#### Scenario: A short distance away
- **GIVEN** an author has no posts
- **WHEN** the author creates a post and then another one 240 m away
- **THEN** both rows store the same `display_location` AND that of the first row has not changed

#### Scenario: Another place
- **GIVEN** an author has no posts
- **WHEN** the author creates a post and then another one 1,300 m away
- **THEN** the second row stores a different `display_location`, 50 to 500 meters from its own position

#### Scenario: Posting while moving
- **GIVEN** an author has no posts
- **WHEN** the author creates twelve posts in a line, each 300 m from the one before
- **THEN** every row's `display_location` is at most 750 meters from its `actual_location`

#### Scenario: The oldest is used, not the nearest
- **GIVEN** an author has an older post whose `display_location` is 600 m from a position and a newer one whose `display_location` is 100 m from it
- **WHEN** the author creates a post at that position
- **THEN** the new row stores the `display_location` of the older post

#### Scenario: Only the shown position is compared
- **GIVEN** an author has a post whose `display_location` is 100 m from a position and whose `actual_location` is 2 km from it, and another author has a post the other way round
- **WHEN** each of the two creates a post at that position
- **THEN** the first author's new row stores the `display_location` of the earlier post AND the second author's new row stores a new one

#### Scenario: A deleted or hidden post still counts
- **GIVEN** an author's only post at a place is soft-deleted or auto-hidden
- **WHEN** the author creates a post at the same position
- **THEN** the new row stores the `display_location` of that post

#### Scenario: Another author has another shown position
- **WHEN** two authors each create a post at the same position
- **THEN** the two rows store different `display_location` values

#### Scenario: The density gate counts the stored position
- **WHEN** an author creates a post at a known place
- **THEN** the per-area density gate counts it in the cell of the `display_location` that the post stores

#### Scenario: A failed lookup creates no post
- **WHEN** the lookup fails or reaches its time limit
- **THEN** the response is HTTP 500 with the normal `internal_error` body AND no `posts` row is created AND the per-area density gate has not counted a post AND neither the response nor the error log contains the position

