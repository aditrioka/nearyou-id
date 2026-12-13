# 11 — Engineering Standards Baseline

**Status: MUST-READ for every product change** (mobile + backend), at BOTH the proposal phase (`/next-change` / `openspec-propose`) and the implementation phase (`/opsx:apply`) — both skills reference this file. It is the architectural design contract that keeps changes built in different sessions fitting the same skeleton: a change that deviates from a rule here MUST either conform or amend this doc in the same PR with rationale (see § Pattern Registry).

Ecosystem-pattern claims verified against ecosystem state **2026-06-10** (dated WebSearch per `openspec/project.md` § pre-implementation re-check rules) — **that stamp is now >1 quarter old; re-verify load-bearing pattern claims at the next substrate change.** Version pins were separately re-verified **2026-10-03** ([`dev/audits/2026-10-03-architecture-review/REPORT.md`](../dev/audits/2026-10-03-architecture-review/REPORT.md) § 12).

Relationship to other canon:
- [`openspec/project.md`](../openspec/project.md) — conventions, CI lint rules, delivery workflow (the 16 code-level invariants live there).
- [`docs/09-Versions.md`](09-Versions.md) — per-pin rationale log. This doc holds the currency *policy* and planned upgrades; 09 holds the *why* per pin.
- [`openspec/specs/mobile-design-system/spec.md`](../openspec/specs/mobile-design-system/spec.md) — machine-checkable mobile UI substrate rules (single-Scaffold inset ownership, loading/refresh split, icon + label rules, Bahasa Indonesia single-language).
- `.claude/skills/mobile-ui-foundation/` (ships via [PR #168](https://github.com/aditrioka/nearyou-id/pull/168)) — per-screen UI/UX application checklist; this doc is the layer *underneath* it: state, navigation, data, backend, versions.

---

## 1. Version currency policy

Pins that were current at the 2026-06-10 stamp: CMP `1.11.1`, Navigation 3 (JetBrains) `1.1.1`, Koin `4.2.1`, JetBrains lifecycle `2.10.0`, compileSdk/targetSdk `36`. **As of 2026-10-03 the alignment set has moved** (CMP `1.12.1`, Nav3 `1.1.2`, Koin `4.2.2`, lifecycle `2.11.0`; Kotlin `2.4.20`; plus security/bugfix patches pgjdbc `42.7.13`, OTel instrumentation `2.31.1-alpha`, Sentry `8.59.0`, Tink `1.23.0`) — the per-pin current-vs-latest table with sources is in [`dev/audits/2026-10-03-architecture-review/REPORT.md`](../dev/audits/2026-10-03-architecture-review/REPORT.md) § 12 until the Q4 currency batch updates `docs/09`.

**Bumps applied by the 2026-06 holistic audit** (rationale rows in `docs/09-Versions.md`):

| Pin | From → To | Driver |
|---|---|---|
| `postgresql-jdbc` | 42.7.7 → 42.7.11 | CVE-2026-42198 (SCRAM iteration DoS) — security, immediate |
| `ktor` | 3.4.1 → 3.4.3 (3.5.0 attempted, rolled back) | 3.4.3 fixed `HttpRequestLifecycle` × `CallLogging.callIdMdc` cascading request failures (directly in our plugin set). The audit landed 3.5.0, rolled back 2026-06-11 (PR [#216](https://github.com/aditrioka/nearyou-id/pull/216), deploy-blocking): KTOR-9546 makes the OTel-instrumented client hang to `HttpTimeout` on every outbound call — rejected two staging deploys at the readiness probe. Upstream fix merged ([open-telemetry/opentelemetry-java-instrumentation#18779](https://github.com/open-telemetry/opentelemetry-java-instrumentation/issues/18779)) but NOT in our pinned 2.28.1 instrumentation pair. Re-attempt 3.5.x ONLY together with an instrumentation-pair release that contains the fix |
| `kotlin` | 2.3.20 → 2.3.21 | drop-in patch |
| `kotlinx-coroutines` / `-serialization` / `-datetime` | 1.10.2→1.11.0 / 1.9.0→1.11.0 / 0.7.1→0.8.0 | bumped together (one PR); serialization 1.11 hides user input from JSON exception messages (PII-safe logs for a social app) |
| `material3` (JetBrains) | 1.10.0-alpha05 → 1.11.0-alpha07 | the CMP-1.11.x-aligned M3 artifact; alpha line is deliberate (stable 1.9.0 strips Expressive APIs) |
| `opentelemetry-bom` / instrumentation | 1.51.0→1.62.0 / 2.25.0-alpha→2.28.1-alpha | instrumentation 2.26.1 fixed CVE-2026-33701; SDK BOM pinned to what the instrumentation BOM requests (1.62.0), never ahead of it — api-internal classes churn between SDK minors (1.63 broke 2.28.1 at runtime) |
| `lettuce` | 6.5.0 → 6.8.2 | last 6.x line; 7.x is a major (deferred) |
| `hikaricp` | 6.3.2 → 6.3.3 | last 6.x patch; 7.x deferred |

**Planned upgrades (deliberate, NOT yet)** — each is a real change with its own migration pass, not a casual bump: Kotlin `2.4.0` (stable context parameters, rich-errors preview; let CMP/Koin/kotest soak first), AGP `8.13.x` then the AGP 9 migration (new DSL; legacy DSL removed in AGP 10, H2 2026), kotest `6.x` (breaking: InstancePerRoot, table-testing artifact split — 118 backend test files affected), Flyway `13.x` (upstream skipped straight past 12 by 2026-10), HikariCP `7.x`, Lettuce `7.x`, DataStore `1.2.1` KMP (only when a multiplatform prefs need appears; tokens stay Keychain on iOS — DataStore is plaintext).

Rules:
1. Version changes only via `gradle/libs.versions.toml` (one documented exception: the Eclipse Temurin base image, pinned in the `Dockerfile` `FROM` lines); authoritative update cadence + per-pin rationale log: [`docs/09-Versions.md`](09-Versions.md) § Pinning Policy.
2. Keep alignment sets in lockstep: {CMP, JetBrains material3, JetBrains lifecycle, JetBrains nav3} on the same release cycle; {OTel SDK BOM, instrumentation BOM}; {kotlinx coroutines/serialization/datetime}.
3. The dated-WebSearch re-check rules in `openspec/project.md` (pre-implementation + apply-phase) apply to every new substrate AND to every "planned upgrades" entry before executing it.

## 2. Mobile architecture contract (`:mobile:app` + `:shared:resources`)

### 2.1 Package layout (canonical shape — amended 2026-10-03 to match the shipped code)

```
id.nearyou.app/
  screens/
    shell/          # app shell: root router, section scaffold, bottom nav, tab host
    routing/        # NavKeys (sealed interface : NavKey), AppEntryProvider, AppNavSerialization, push-tap routing
    <feature>/      # one package per screen/feature: XxxScreen.kt + XxxViewModel.kt + XxxUiState.kt
  ui/
    components/     # design-system composables shared by ≥2 screens (reuse-first: scan here BEFORE writing a new one)
    <concern>/      # cross-screen UI seams (ads, billing, timeline) — composables only, no screen
  data/<feature>/   # XxxApiClient (DTOs colocated) + XxxRepository — target home for NEW data-layer code
  <feature>/        # LEGACY data-layer packages (timeline/, search/, referral/, username/, post/, …): ApiClient + Repository live here today
  auth/ location/ network/ config/ di/ diagnostics/ push/ consent/ analytics/  # cross-cutting singletons
```

This is the shape the code actually has (2026-10-03 audit § 1: 60 of the files added since the 2026-06 audit landed under `screens/<feature>`, none under a `ui/<feature>` package; the earlier "`ui/<feature>` + `navigation/`" target was never adopted). **New screens go in `screens/<feature>/`; new data-layer code goes in `data/<feature>/`.** Legacy top-level `<feature>/` data packages move only as a mechanical move (package decl + imports, zero logic edits) with the full mobile test gate green in the same commit — never as drive-by churn.

**Canonical shared list/feed primitives (`ui/components/`, audit 05-#11).** A list-bearing screen MUST reuse these rather than re-rolling private state composables (the drifting copies are how `mobile-design-system` list contracts diverged across screens): the **list-state kit** (`ListScrollableState` / `ListLoadingState` / `ListCenteredMessageState` / `ListErrorState` + the timeline read-cap pair `SoftLimitBanner` / `HardLimitState`, in `ListStates.kt`) for the non-`Content` states, the generic **`PostFeedList<T>`** for a paginated post feed, `PostCard` + `LetterAvatar` for the card itself, and `LoadMoreFooter` / `LoadMoreOnScrollEnd` for infinite-scroll. Each non-`Content` state takes the host's `testTag` and renders inside a single-item scrollable so pull-to-refresh works from it. A screen whose state genuinely diverges (e.g. a directive empty with a CTA) composes its own content inside `ListScrollableState(testTag = …)` — it does NOT re-roll the scrollable wrapper. A list that renders a state **below its own items** (the profile's header + tab list, `profile-post-tabs`, where the wrappers' own scrollable cannot nest in the `LazyColumn`) uses the kit's in-list bodies `ListLoadingContent` / `ListMessageContent` / `ListErrorContent` (the same bodies the wrappers call) inside a `PostFeedList` `header` item — never a private copy. Adding a *second* list-state pattern for one of these concerns is a Pattern-Registry fork (§ 4) — amend that section first.

**Shared components that read an app-wide UI signal (registered by `timeline-cap-upsell-and-purchase-lag`).** A `ui/components/` composable that must react to an app-wide signal does not resolve Koin inline. When every host must get the safe behavior by default, the composable takes the value as a parameter defaulted to that signal's fail-safe resolver in `ui/<concern>/`, for example `premiumActivating: Boolean = rememberPremiumActivating()` from `ui/billing/`. Every host then gets the behavior with no wiring. When each host opts in instead, the host resolves the signal and passes it down, and the parameter defaults to off: `PostFeedList`'s `adFrequency` / `adSlot` from `rememberTimelineAds()`. The resolver itself does the fail-safe `getKoin().getOrNull<…>()` lookup (the `rememberTimelineAds` / `rememberPremiumConfirmed` idiom). A caller with no Koin context at all, such as a bare component test or a preview, passes the value explicitly, because `getKoin()` throws when Koin was never started. The decision stays in the shared component. ViewModels do not model a presentational bit that every surface renders the same way.

### 2.2 State management

- Screen-level state holder = **androidx `ViewModel` in commonMain** (JetBrains lifecycle), obtained inside the Nav3 entry via **`viewModel { XxxViewModel(koinInject(), …) }`** (the shipped pattern at all 27 call sites; `koinViewModel()` is an acceptable equivalent, not a requirement) — either way the instance is scoped to the Nav3 entry by `rememberViewModelStoreNavEntryDecorator` (see 2.3) and cleared when the entry is popped. Plain `*Flow`/`*State` holder classes are legacy; do not add new ones for screens. [verified d.android.com state-production 2026-05-14; kotlinlang compose-viewmodel 2026-06-08]
- Expose ONE `StateFlow<XxxUiState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), initial)`. Collect with `collectAsStateWithLifecycle()` (works in commonMain via JetBrains lifecycle-runtime-compose). **Known debt (2026-10-03 audit § 1):** the audit counted 8 of 27 ViewModels exposing several `StateFlow`s (`SettingsViewModel` 8; `SearchViewModel` was consolidated by `search-entry-gate-and-post-hydration`, `PostDetailViewModel` by `post-detail-vm-reply-delete-restyle`, `ConsentSettingsViewModel` by `consent-read-reconcile` and `PostCreationViewModel` by the composer app-bar restyle, #574) — consolidate when a VM is next touched; do not open standalone consolidation PRs.
- **A ViewModel whose whole state is one private `MutableStateFlow` MAY expose it via `asStateFlow()`** instead of `stateIn`: there is no upstream to share, and a `TextField`-bound draft must not take the async hop a `combine(...).stateIn(...)` adds. App-wide flows it reads (e.g. `SelfProfileCache.identity`) are collected in `viewModelScope` and folded into that one state. Precedents: `EditPostViewModel`, `SettingsDataExportViewModel`, `PostCreationViewModel` (#574).
- **A sibling ViewModel's read-only `StateFlow` MAY be a constructor input** (registered by `username-cooldown-entry-and-downgrade-banner`): pass it at the `viewModel { … }` construction call inside the same Nav3 entry. Both ViewModels live in the entry's one `ViewModelStore`, so they are created and cleared together, and the consumer's `combine(...).stateIn(viewModelScope, …)` ends with it. Use it to reuse a read the sibling already makes instead of issuing a second request; the consumer never writes it. Precedent: `SettingsUsernameEntryViewModel(…, SettingsViewModel.hideDistancePremium)`. App-wide facts stay Koin-resolved flows (§ 2.3, e.g. `premiumConfirmed`).
- UiState shape: `sealed interface` when states are mutually exclusive (Loading/Content/Error); `data class` when fields vary independently (e.g., list + isRefreshing + errorBanner). Initial-load vs refresh are SEPARATE fields per the `mobile-design-system` spec.
- **One-shot events are state, not streams**: model as nullable UiState fields consumed via an `onXxxShown()` callback that clears them. `Channel`/`SharedFlow` ViewModel→UI event buses are an anti-pattern (official guidance: "ViewModel events should always result in a UI state update"). [verified d.android.com ui-layer/events 2026-05-18]
- Business/data work never launches from composables; it goes through the ViewModel (`viewModelScope`). No `GlobalScope`, no `CoroutineScope()` ad-hoc construction in UI code.
- **Must-complete writes run their network leg under `withContext(NonCancellable)`** (registered by `post-detail-vm-reply-delete-restyle`). Popping a Nav3 entry clears its ViewModel and cancels `viewModelScope`. A user-initiated POST/PATCH/DELETE that is already in flight must still finish: the server may apply it anyway, and aborting it only loses the client's view of the result. Wrap only the write call, and claim the in-flight guard synchronously before the launch. The state update after it is skipped once the VM is gone. Reads stay cancellable. The shared client's `HttpTimeout` bounds an orphaned write. Precedent: `PostDetailViewModel` (like / reply / delete / report / block), the `SettingsViewModel` logout wipe, and `TokenRefresher` (#406). Other writing VMs are swept in #577.

### 2.3 Navigation 3 (final substrate decision — optimize, never relitigate)

- Back stack: `rememberNavBackStack(...)` owned by the shell composable; keys are a `sealed interface ... : NavKey`, every key `@Serializable`.
- **KMP-mandatory**: pass a `SavedStateConfiguration` with a `SerializersModule { polymorphic(NavKey::class) { subclass(...) } }` — Android's reflection-based NavKey serialization does NOT work on iOS; missing this breaks iOS state restoration silently. Every new NavKey MUST be registered in the module. [verified kotlinlang compose-navigation-3 2026-05-21]
- Decorator order when overriding `entryDecorators`: `rememberSaveableStateHolderNavEntryDecorator()` FIRST, `rememberViewModelStoreNavEntryDecorator()` SECOND (the saveable decorator provides the `SavedStateHandle` plumbing the ViewModel decorator needs; without the ViewModel decorator, Koin VMs scope to the Activity and never clear). [verified DAC nav3 save-state 2026-06]
- Entries via `entryProvider { entry<Key> { } }` DSL; Koin screens declared with `navigation<Key> { }` modules + `koinEntryProvider` where applicable.
- Predictive back: use `NavigationEventHandler`; `PredictiveBackHandler` is deprecated since CMP 1.10. iOS start-edge swipe-back comes via navigationevent — do not hand-roll gesture handling.
- Deep links: manual URI→NavKey mapping at app entry for now; migrate to `UriDeepLinkMatcher`/`DeepLinkUri` when the JetBrains 1.2 port ships (androidx 1.2.0-alpha03 added first-class deep links).
- Tabs/sections inside the Home shell are pager/Tab state, NOT NavKeys (per `mobile-design-system`); the back stack holds screen-level destinations only.
- **Refreshing a screen when something outside it changed** (an overlay returned, an app-wide fact moved, a shell-owned count changed) — pick by what changed, never a `Channel`/`SharedFlow` bus or a Nav3 result (registered by `feed-refresh-on-post-and-radius-backstop`):
  - **Data the overlay itself edited that this screen shows.** A silent `ON_RESUME` re-read in the screen's VM, e.g. post detail after an edit, the self profile.
  - **An app-wide fact.** A Koin-single `StateFlow` the VM observes, e.g. `PremiumEntitlementSession.purchaseConfirmed`.
  - **A per-navigation outcome that must refresh specific HomeRoute feeds** (a successful post). The host (`appEntryProvider`) raises a one-shot flag; the HomeRoute entry consumes it into a `rememberSaveable` key passed down to the feed VMs (`onFeedReloadKey`). The key is saveable so it survives rotation together with the VMs.
  - **A shell-owned signal that the server holds newer data for a section** (the Notifikasi unread-badge count, registered by `mobile-notifications-grouping-and-freshness`). The shell passes the value down as a plain parameter. The section bridges it with `LaunchedEffect(viewModel, value) { viewModel.onXxx(value) }`, the `onFeedReloadKey` mechanics, and the VM decides whether to reload. Its first report is only recorded; it reloads only when the value changed and still names data the loaded state lacks; a report during an in-flight load queues one trailing reload, which runs only if the settled data still falls short. It is not a sibling-`StateFlow` constructor input (§ 2.2), because collecting in `viewModelScope` would re-fetch while the section is off-screen.

### 2.4 Compose performance

- Strong skipping is compiler-default — never disable; don't blanket-annotate `@Stable`/`@Immutable` "for safety" (post-2.0.20 advice: annotations matter cross-module or with expensive `equals` only).
- Lazy lists: stable `key` + `contentType` on every `items()` over domain lists.
- Use `derivedStateOf` only to rate-limit composition reads; `snapshotFlow` for state→Flow bridges; never compute derived list state inline per recomposition.
- List-bearing UiState fields: plain `List<T>` is acceptable under strong skipping (the shipped state — `kotlinx.collections.immutable` is not on the classpath and no recomposition problem has been measured). Adopt `ImmutableList` **only** when a recomposition issue is measured on a specific screen (Layout Inspector / `composeCompilerReports`), and declare external stable types via `stabilityConfigurationFiles` (plural API — singular is deprecated) when needed.
- iOS: concurrent rendering is default since CMP 1.11 (no manual flags); `Modifier.preferredFrameRate(...)` may cap static screens.
- Fonts: keep the `FontFamily.Resolver.preload()` + LaunchedEffect pattern for bundled fonts (NearYouTypography precedent).
- Release Android builds: R8 + `proguard-android-optimize.txt`; baseline profiles are a planned (not yet wired) optimization — Benchmark KMP support is still alpha.

### 2.5 expect/actual & platform code

- Prefer `interface` in commonMain + per-platform implementation bound in Koin platform modules. `expect class` is still Beta — reserve expect/actual for top-level functions (e.g., `httpClientEngine()`). [verified kotlinlang expect-actual, current]
- Kotlin/Native: ObjC *category* members need explicit `import platform.<Framework>.<symbol>` — compile-only, Linux CI can't catch; run `linkDebugFrameworkIosSimulatorArm64` locally when touching iosMain.
- Permissions, lifecycle bridges, and platform services live behind commonMain interfaces; androidMain/iosMain hold ONLY the actuals + platform wiring (no business logic).
- **Apple-paid services (2026-10-03, `docs/08` Open Decision #37):** the iOS actual for a capability that needs the paid Apple Developer Program (APNs push, Sign in with Apple, App Attest) MAY ship as an explicit NoOp / null-returning actual (the `IosFcmTokenProvider` → `null` precedent) **with** an `apple-paid` issue and a deferred requirement in the spec (`docs/12` § 3). Every new `expect` still gets an iOS actual; the module must link on iOS (`linkDebugFrameworkIosSimulatorArm64`) and DoD #2 is unchanged.

### 2.6 Data layer (mobile)

- Per feature: `XxxApiClient` (HTTP + DTOs, kotlinx.serialization) + `XxxRepository` (domain mapping, token/session concerns delegated to the auth layer). ViewModels talk to repositories, never to ApiClients.
- One shared `HttpClient` from `HttpClientFactory` (Auth bearer plugin + single-flight refresh via `TokenRefresher`); never construct ad-hoc clients per feature.
- **Session invalidation lives only in that shared client (#595).** A terminal `401` is either a rejected refresh, or a retry rejected after a successful refresh (the `TerminalUnauthorized` guard → `TokenRefresher.invalidateRejected`, single-flight, current-token-only). Either way, `SessionInvalidator.invalidate()` runs inside `auth/TokenRefresher.kt` and nowhere else. A repository maps the terminal `401` to its session-redirect outcome; it never invalidates. Pinned by `SessionInvalidationSourceGuardTest`.
- DTO field names MUST match the wire truth in `TimelineRoutes.kt`-style route files (mixed-case precedent — specs' snake_case JSON examples are stale; trust the Kotlin DTOs serverside).
- Error modeling: each feature exposes a sealed `XxxOutcome` (success/typed-failures) at the repository boundary; exceptions don't cross into ViewModels. Retries: Ktor client `HttpRequestRetry` with `exponentialDelay()` where idempotent — no hand-rolled retry loops. One registered exception: `TokenRefresher` retries the refresh `POST` once, immediately, when it fails in transit or with a `5xx` (#673). The server may already have rotated the token, and it accepts a replay of the same token only inside its 30 s overlap window, so the retry must be immediate and single. A later replay is reuse detection, which signs the user out everywhere. It is a second `client.post` rather than an `HttpRequestRetry` policy: that plugin retries GETs only here, and the second call gets its own 15 s timeout budget.
- **Realtime-consumer seam (registered by `mobile-chat-screen`).** The canonical pattern for a mobile realtime/streaming consumer: a **vendor-SDK-free interface** (`ChatRealtimeSubscriber` returning a cold `Flow<…Inbound>`) + inbound model + a token-fetch fun-interface, living in a **KMP `:infra:*` module** (`:infra:supabase-realtime`) alongside the single vendor-SDK implementation (invariant #16 — the supabase-kt import is fenced there; `:mobile:app` consumes only the interface, with the vendor dep `implementation`-scoped so it never reaches the app's compile classpath). The consuming **route-scoped `ViewModel`** merges the cold inbound `Flow` into its REST-backed list with **id-based dedupe** (update-in-place; redaction terminal), reconciles optimistic-send temp ids to server ids, triggers a **REST resync on every (re)subscribe** (no-outbox recovery), and tears the subscription down on `onCleared`. A realtime/token failure degrades to REST-only, never error chrome. **Future realtime features (presence, typing, read receipts) build on THIS seam — do not derive a parallel one.** The publish side mirrors it (`ChatRealtimeClient` in JVM `:core:domain`); a post-swap Ktor-WebSocket transport replaces both impls behind the same two interfaces.

### 2.7 Mobile testing

- Pure state projections + repositories + ViewModels → commonTest (kotlin.test; coroutines-test `runTest`).
- Screen behavior → Robolectric `*ScreenTest` in androidUnitTest; MUST be added to the Release-variant exclude; verify with `:mobile:app:testDevReleaseUnitTest` too. Async real-flow tests poll with `waitUntil`, not `waitForIdle`. `waitUntil` only advances the compose clock and sleeps; it never runs Robolectric's paused main looper. A semantics query in the predicate (`onAllNodes…().fetchSemanticsNodes()`) idles the looper implicitly. A predicate on plain state (a counter, a back stack, a callback flag) whose change needs a `Dispatchers.Main` resume after a MockEngine round-trip must idle it itself: `waitUntil { shadowOf(Looper.getMainLooper()).idle(); cond }` (#607). State the MockEngine handler records on its IO thread needs no idle when the request is issued directly; one issued after an earlier round-trip (a 401 refresh + retry, a sequential load) waits on a Main resume, so it needs the idle too. A recorder that several concurrent handlers write must be thread-safe (`CopyOnWriteArrayList`).
- On-device evidence for a screen behind sign-in → a render smoke in `src/androidInstrumentedTest` (fakes via Koin, the `*ScreenTest` idiom; screenshots to the app's external `files/screenshots/`), run on Firebase Test Lab by `scripts/test_android.sh` / `instrumented-test.yml`. Keep it to smokes: behavior coverage stays in Robolectric.
- iOS-specific behavior → `src/iosTest` with K/N-legal test names; `:mobile:app:iosSimulatorArm64Test`.
- v1 `runComposeUiTest` is deprecated as of CMP 1.11 — new tests SHOULD target the v2 ComposeUiTest API (note: v2 defaults to `StandardTestDispatcher`; advance the clock or keep `waitUntil` polling). Migrating existing tests is a tracked follow-up, not drive-by churn.

### 2.8 UI mockup reference (canonical visual target)

[`dev/mockups/nearyou-screens-mockup.html`](../dev/mockups/nearyou-screens-mockup.html) is the **canonical visual reference** for mobile screens — a 20-frame Material 3 board (light + dark) rendered from the real theme tokens (`NearYouColorScheme.kt`, Plus Jakarta Sans, the coral `locationPin` / amber `premiumBadge` accents). [`dev/mockups/nearyou-premium-tenure-badges.html`](../dev/mockups/nearyou-premium-tenure-badges.html) is the companion concept board for the premium-tenure badge/animation system. Frame inventory + consumption guide: [`dev/mockups/README.md`](../dev/mockups/README.md).

- **Every UI-affecting change (proposal AND implementation) MUST consult the matching frame(s) before building.** Render the HTML — open it in a browser/preview, or capture it via a browser screenshot tool, whichever gives the agent the clearest read — then translate to Compose Multiplatform idioms (the M3 components per § 2.1–2.6, theme tokens not literals). For exact spacing / typography / token mapping / animation parameters, generate the per-frame **measurement annex** (`dev/scripts/mockup-measure.sh <board> <frame-no>` — README step 4) instead of reading pixel offsets off a screenshot; the annex is on-demand output, never committed.
- **Precedence**: `openspec/specs/` + `docs/02/03` govern *behavior*; the mockups govern *look and layout*. On conflict, specs/docs win — flag the divergence instead of silently following the mockup. Frame captions cite the governing doc per element and tag each frame as shipped ("Sudah ada") vs proposed ("Usulan").
- Mockups are HTML/CSS approximations: treat spacing/sizing as **dp intent on the 4dp grid**, not pixel-perfect contracts; the M3 component named in the caption is the source of truth for its metrics.
- Admin-panel counterpart of this rule: § 3.6.

## 3. Backend architecture contract (`:backend:ktor` + `:infra:*`)

### 3.1 Layering & boundaries

- Package-by-feature; inside a feature: `XxxRoutes` (thin: parse/validate/authenticate/respond) → `XxxService` (business rules + transaction boundary) → repository/JDBC (SQL). Routes never touch SQL; services never read `ApplicationCall`.
- DTOs (request/response `@Serializable` types) live with routes; domain types and SQL rows do not leak into response shapes.
- Cross-feature access goes through the other feature's service/repository interface — never its tables. Vendor SDKs only inside `:infra:*` (existing invariant).

### 3.2 JDBC & connection discipline (the #1 backend perf rule)

- Every JDBC call runs on a **bounded dispatcher sized to the Hikari pool**: `Dispatchers.IO.limitedParallelism(maxPoolSize)` exposed via DI (single shared instance) — never raw `Dispatchers.IO` (its 64-thread default lets request floods queue on the pool and starve unrelated IO), never the Netty event loop. [verified kt.academy dispatcher-for-backend; ktor.io 2026-06]
- One transaction per service-level operation; open/commit/rollback in a helper, not scattered `connection.use {}` with implicit autocommit where multi-statement consistency matters.
- Hikari pools stay SMALL per Cloud Run instance (2–10); `maxInstances × poolSize` must fit the Supavisor budget (with the one sanctioned second pool, the admin module's 3-connection `admin_app` pool from #546, that is `maxInstances × (poolSize + 3)`); `maxLifetime` below the pooler idle timeout. Supabase transaction-mode pooling (:6543) requires `prepareThreshold=0` (server-side prepared statements off). [verified supabase.com docs 2026-06]
- Test pools: `autoClose(hikari())` + size 2 (CI `max_connections` budget precedent, PR #157).

### 3.3 HTTP, serialization, plugins

- ONE shared `Json` instance: `ignoreUnknownKeys = true`, `explicitNulls = false`, `encodeDefaults = false`, never `isLenient`. kotlinx.serialization remains the right choice (compile-time codegen beats reflection-based mappers on JVM benchmarks). Keep serialization ≥1.11's debug-info-off default in prod (hides user input from parse-exception messages).
- Standard plugin set: ContentNegotiation, StatusPages (single error envelope), CallId + CallLogging with `callIdMdc` (safe ≥ Ktor 3.4.3), Compression (**responses only** — request decompression would inflate bodies after the size cap counted them), RequestBodyLimit, Caching/ConditionalHeaders where responses allow (no `CachingHeaders` on the authenticated admin subtree: its session gate owns `Cache-Control`, § 3.6), RequestValidation for input-shape checks (length guards remain the lint-enforced backstop).
- **Request-body size (Pattern Registry):** ONE application-wide `RequestBodyLimit` with a path-keyed resolver (`common/RequestBodyLimits.kt` `requestBodyLimitFor`) — 64 KiB default; a route that needs MORE gets its override in that resolver only (an application-level pre-check runs before routing, so a route-level install cannot raise it). A route that needs LESS keeps its own tighter `contentLength()` guard. Never read a raw body without a cap.
- Rate limiting stays Redis-backed custom (`computeTTLToNextReset` invariant); Ktor's built-in RateLimit plugin is per-instance in-memory — wrong on Cloud Run, do not adopt.
- Remote-Config staleness budget: server-side flag reads go through OUR Redis cache (`remote_config:{flag:*}`, 5-min default TTL — the staleness is ours, not Firebase's; server Admin SDK has no real-time channel). A genuinely emergency kill-switch flag MUST ship with a per-flag short TTL override (30–60 s) in the same change that introduces it (operator-ratified 2026-06-11; first expected candidate: `image_upload_enabled`). Dedicated streaming flag platforms (<200 ms) are deliberately NOT adopted at MVP scale.
- Engine: **Netty stays** (CIO is HTTP/1.1-only and slower in community benches; Netty is the h2c path if ever needed). Set `shutdownGracePeriod`/`shutdownTimeout` to fit Cloud Run's termination window.
- Streaming/pagination: timeline-style endpoints stay cursor-paginated (no OFFSET); response sizes bounded by limits validated at the route. **Deliberate exception: search** (`GET /api/v1/search`) keeps OFFSET pagination — results are relevance-ranked and shallow-paged (users rarely go past the first pages), so keyset's deep-page advantage doesn't apply, and a stable cursor over a mutating tsv-ranked result set is ill-defined. Operator-ratified 2026-06-11 (audit finding 03-#13); revisit only if search depth telemetry says otherwise.

### 3.4 Cloud Run runtime posture

- Startup CPU boost ON; gen2 env; default concurrency 80 is fine for Netty — the real bound is the DB pool budget (3.2). JDK 21+ now, JDK 25 LTS target (AOT cache 2–4× startup when we get to it; `synchronized` virtual-thread pinning removed since JDK 24 — JEP 491). Virtual-thread dispatcher for JDBC is an endorsed alternative to limitedParallelism once on JDK 21+ — adopt deliberately, not drive-by.

### 3.5 Backend testing

- kotest JUnit5 specs; `@Tags("database")` for service-container tests; deterministic seed-table inputs (deep-ocean coords pattern — project.md § Test-data conventions); migrations boot once per JVM via `KotestProjectConfig`.

### 3.6 Admin panel UI (Pebble + HTMX) — mockup reference (canonical visual target)

[`dev/mockups/nearyou-admin-mockup.html`](../dev/mockups/nearyou-admin-mockup.html) is the **canonical visual reference** for every `/admin/*` surface — a 25-frame board covering ALL admin features (shipped and planned, including the appeal-review workflow of docs/08 § Open Decisions #2 at frame 23), rendered from the same theme tokens as the mobile board (`NearYouColorScheme.light`, Plus Jakarta Sans, brand logo vector). Frame inventory + consumption guide: [`dev/mockups/README.md`](../dev/mockups/README.md).

- **Every admin-UI-affecting change (proposal AND implementation — whatever the skill) MUST consult the matching frame(s) before building.** Render the HTML (browser / preview / headless Chrome screenshot — agent's choice); for exact spacing / typography / token mapping, generate the per-frame **measurement annex** (`dev/scripts/mockup-measure.sh <board> <frame-no>` — README step 4; on-demand output, never committed); then translate to the panel's idioms: Pebble templates + HTMX fragment swaps (with the existing no-JS fallback discipline) + **vendored vanilla CSS** (design tokens as CSS custom properties copied from the board's `.frame` block). No client framework, no CDN assets, no inline styles in production templates. No inline scripts either: no `<script>` without `src`, no `on*=` handler attributes, and no eval-dependent htmx (`hx-on`, `hx-vars`, `js:` values, `hx-trigger` filters). All panel JS lives in the one vendored `admin/static/admin.js`, re-pinned in `htmx.min.js.SHA256SUMS` on every edit, so the panel runs under the CSP `'self'` that every response carries (`AdminSecurityHeaders`; `AdminTemplateStyleTest` enforces both rules). No admin handler sets `Cache-Control`: the session gate (`AdminAuthProvider`) marks every authenticated response `no-store`, and a new route outside the gate must be added to `AdminCacheControlTest`'s reviewed list (#660).
- **Status tags are load-bearing.** "Sudah ada" frames mirror shipped `templates/admin/*.peb` fields/columns/actions — their *styling* is the target, their *content contract* is already spec-bound (restyling them is a regular PR). "Usulan" frames (and "Usulan" elements inside shipped frames) need their OpenSpec change / design doc before any of their behavior ships.
- **Responsive contract (frame 4b).** Panel CSS is fluid via vanilla media queries: sidebar → hamburger drawer below ~1024 px, filter bars collapse to a "Filters (n)" disclosure + active chips, queue/triage surfaces are card-based (stack naturally), data tables get `overflow-x:auto` below ~900 px. Board frames are fixed-width *snapshots* of that contract — never implement fixed-width layouts from them.
- **Precedence**: `openspec/specs/admin-*` + `docs/07-Operations.md` govern *behavior*; the board governs *look and layout*. On conflict, specs/docs win — flag the divergence instead of silently following the mockup.

## 4. Cross-cutting engineering principles

- **SRP per file**: a screen file holds one screen; a service holds one feature's rules. Soft cap ~400 LOC for UI files, ~500 for services — crossing it is a signal to decompose, not a hard lint.
- **Reuse-first (rule of three)**: before writing a composable/helper, scan `ui/components/` + the feature packages for an existing one; extract to shared only at the 2nd-3rd use site. No speculative abstractions (YAGNI) — but also no third copy-paste.
- **Dependency direction**: UI → ViewModel → Repository → ApiClient/DB; backend routes → service → repository. Never skip layers in either direction; DI binds interfaces at module seams.
- **Naming coherence**: follow the existing feature's naming when extending it (`XxxScreen`/`XxxViewModel`/`XxxUiState`/`XxxRepository`/`XxxApiClient`/`XxxRoutes`/`XxxService`). One concept, one name — don't introduce synonyms (`Flow`/`Controller`/`Manager`) for an existing role.

### Pattern Registry (anti-patchwork mechanism)

The canonical pattern per concern is the one in this doc (state §2.2, nav §2.3, data §2.6, backend layering §3.1, UI substrate → `mobile-design-system` spec). **A change that wants a DIFFERENT pattern for a listed concern MUST amend this doc in the same PR with the rationale — no silent second patterns.** Reviewers treat an unexplained pattern fork as a blocking finding. This is the enforcement seam that prevents "component added later doesn't fit the skeleton built earlier".

## 5. Definition of Done (every product change)

1. All spec'd scenarios have tests; deferrals need explicit operator buy-in (CLAUDE.md § Engineering judgment).
2. Gates green locally before push: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`; mobile-touching changes add `:mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`; mobile-touching changes also run `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac. iOS is not in PR CI (STG-42, 2026-12-10); when no Mac is at hand, run the manual `ios-test` workflow on the branch instead (`openspec/project.md` § Mobile-First to Full-Demo Priority, item 4).
3. **UI-affecting changes: manual bring-up via `verify-loop` BEFORE archive** — screenshot evidence in the PR body, checklist pass per `mobile-ui-foundation`. "Tests green" alone is NOT done for UI; this gate exists because build-green-but-broken-on-device was this project's recurring failure mode. **The evidence source is context-routed (verify-loop handles it automatically):** a **local** session brings the change up on the Android emulator and screenshots it (the iOS-simulator bring-up is skipped during the Android-first staging push, `openspec/project.md` § Mobile-First to Full-Demo Priority, item 4, 2026-12-06); a **cloud** session (no emulator possible) runs it on a real device via Firebase Test Lab — `scripts/run_on_device.sh` (Robo + screenshots/video) and/or the `device-run.yml` PR comment — and links that as the evidence. Either way the gate is the same: the change is observed running on a device surface, not just compiled. Routing is automatic via `scripts/_testing_context.sh`; never hand-pick emulator-vs-farm.
4. Runtime-impacting backend changes: pre-archive staging branch deploy + smoke (project.md § Staging deploy timing).
5. Dated re-checks honored (new substrate / spec-revision rules in project.md).
6. PR title/body current at the phase boundary (project.md hard rule).
