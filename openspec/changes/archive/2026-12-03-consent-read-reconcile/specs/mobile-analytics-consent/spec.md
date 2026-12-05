## RENAMED Requirements

- FROM: `### Requirement: Toggles default to analytics OFF, crash ON, ads OFF (the V2 column default), with no GET round-trip`
- TO: `### Requirement: Toggles default to analytics OFF, crash ON, ads OFF (the V2 column default), then show the server's stored consent until the user acts`

## MODIFIED Requirements

### Requirement: Toggles default to analytics OFF, crash ON, ads OFF (the V2 column default), then show the server's stored consent until the user acts

`ConsentScreen`'s initial toggle state SHALL be `analytics = false`, `crash = true`, `ads_personalization = false`: the `users.analytics_consent` V2 default. The default state SHALL be injectable for testability (the `ConsentViewModel` initial-value parameters), not read from wall-clock or platform state.

On entry, `ConsentViewModel` SHALL issue one consent read (`GET /api/v1/user/consent` via `ConsentFlow.fetchConsent()`):

- **Applying the result.** When the read succeeds before the user has changed any toggle or tapped continue, the toggles SHALL take the server's stored values. The two entry paths behave differently:
  - at signup the server returns the just-created V2 defaults, so nothing visibly changes;
  - at a RootRouter re-gate it shows the account's real choices, so "continue" re-affirms them instead of overwriting a prior decline with the defaults.
- **Late result.** A read that resolves after the user acted SHALL be discarded.
- **Failed read.** A failed read SHALL keep the defaults and show no error.
- **No snapshot write.** The read SHALL NEVER write `ConsentSnapshotStore`. Only a confirmed submit `200` writes it, so the read alone cannot satisfy the RootRouter re-gate's completion flag.
- **Crash decline.** When the applied read carries `crash = false`, the ViewModel SHALL apply that decline to the crash gate at once (`onCrashConsentChanged(false)` → `CrashReportingController.stop()`), so a server-side decline is honored before the user confirms. A read with `crash = true` changes no crash state: re-enabling waits for the confirmed submit.

#### Scenario: Default toggle states match the V2 column default

- **WHEN** `ConsentScreen` is composed with no prior interaction and the consent read is unavailable
- **THEN** the Analytics switch is OFF AND the Crash Reporting switch is ON AND the Ads Personalization switch is OFF

#### Scenario: The server's stored consent is shown before the user acts and is never persisted by the read

- **GIVEN** a `ConsentViewModel` over a fake `ConsentFlow` whose read returns `{analytics = true, crash = false, ads_personalization = true}` AND an empty recording `ConsentSnapshotStore`
- **WHEN** the ViewModel is constructed and the read completes with no user interaction
- **THEN** `uiState` shows analytics ON, crash OFF, ads ON AND `ConsentSnapshotStore.read()` is still `null`

#### Scenario: A read that resolves after the user toggled is discarded

- **GIVEN** a `ConsentViewModel` whose consent read suspends and a recording crash-consent callback
- **WHEN** the user toggles Analytics ON and only then the read resolves with `{analytics = false, crash = false, ads_personalization = false}`
- **THEN** `uiState` still shows Analytics ON, Crash ON, Ads OFF (the user's state, not the read) AND the crash-consent callback did not fire

#### Scenario: A read that resolves after continue is discarded, even after a failed submit

- **GIVEN** a `ConsentViewModel` whose consent read suspends and whose submit resolves to `RetryableError`
- **WHEN** continue is tapped, the submit fails, and only then the read resolves with `{analytics = true, crash = false, ads_personalization = true}`
- **THEN** `uiState` still shows the submitted defaults (analytics OFF, crash ON, ads OFF): the "user acted" guard is sticky and does not reset when the in-flight flag clears

#### Scenario: A server crash decline is applied at once

- **GIVEN** a `ConsentViewModel` whose read returns `{analytics = false, crash = false, ads_personalization = false}` and a recording crash-consent callback
- **WHEN** the read completes with no user interaction
- **THEN** the crash-consent callback received exactly `false` AND the snapshot store is still empty

### Requirement: ConsentScreen state is owned by an entry-scoped ConsentViewModel

`ConsentScreen` SHALL hold NO screen state in composition-scoped `remember { mutableStateOf(...) }` and SHALL launch NO network work on `rememberCoroutineScope()`. Instead the mobile app SHALL ship a `ConsentViewModel` (androidx `ViewModel` in commonMain, file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/screens/consent/ConsentViewModel.kt`), resolved via `viewModel { … }` scoped to the `ConsentRoute` Nav3 entry (docs/11 §2.2), that owns the three consent toggles (analytics / crash / ads), the submit outcome, and the in-flight flag. The ViewModel SHALL expose exactly ONE `uiState: StateFlow<ConsentUiState>` produced from a private `MutableStateFlow<VmState>` via `stateIn(viewModelScope, WhileSubscribed(5_000), initial)`, where the projection delegates to the existing pure `consentUiState(outcome, inFlight)` and surfaces the three toggle values for the `Switch` rows. The toggles SHALL seed from injectable `initialAnalytics`/`initialCrash`/`initialAdsPersonalization` constructor params (defaults OFF / ON / OFF — the V2 column default), after which the entry consent read SHALL replace them while the user has not acted (see the toggles-default requirement). Because the state holder is an entry-scoped ViewModel, an Android configuration change SHALL NOT reset the three toggle selections or the outcome/in-flight state, and the consent PATCH — launched on `viewModelScope` — SHALL NOT be cancelled by recomposition or configuration change. The submit-success durable-snapshot write, the single-in-flight double-tap guard, the status-driven outcome mapping with no fallthrough, the post-failure non-trapping skip, and PII discipline SHALL be preserved exactly.

#### Scenario: ConsentViewModel exposes one uiState StateFlow via stateIn

- **WHEN** inspecting `ConsentViewModel`
- **THEN** it exposes a single `uiState: StateFlow<ConsentUiState>` projected from one private `MutableStateFlow<VmState>` via `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), …)` AND the projection's value equals `consentUiState(outcome, inFlight)` for the held state, with the three toggle booleans surfaced for the switch rows

#### Scenario: Consent toggle selections survive a configuration change

- **GIVEN** a `ConsentViewModel` seeded with the defaults (analytics OFF, crash ON, ads OFF) on which the user has flipped analytics ON and crash OFF
- **WHEN** the screen composition is recreated (the configuration-change case) and re-collects the **same** entry-scoped ViewModel's `uiState`
- **THEN** the re-collected `uiState` still reflects analytics ON, crash OFF, ads OFF (the toggle selections were retained by the ViewModel, not reset to the defaults)

#### Scenario: Double-tap continue issues exactly one PATCH and the snapshot is written only on success

- **GIVEN** a `ConsentViewModel` backed by a fake `ConsentFlow` that counts `submitConsent(...)` calls (responding `Success` after a suspending delay) and a recording `ConsentSnapshotStore`
- **WHEN** the continue action is invoked twice in rapid succession before the first completes
- **THEN** exactly one `submitConsent(...)` call is recorded (the in-flight guard) AND on the `Success` the ViewModel wrote the submitted toggle triple to `ConsentSnapshotStore` exactly once BEFORE raising the done navigation one-shot; AND when the submit instead resolves to `RetryableError` no snapshot is written and `uiState.value` shows the retryable banner with the non-trapping skip available

### Requirement: The consent snapshot is durably persisted across sessions

The device-local `ConsentSnapshotStore` SHALL be durably persisted across process restarts via a platform `expect/actual` binding (Android `SharedPreferences` / iOS `NSUserDefaults` — non-secret consent flags, the no-new-pin storage family beside `SecureTokenStore`), replacing the prior in-memory binding. The persisted triple SHALL always be a server-acknowledged value: the submitted triple once its `PATCH` returns `200` (the server stores exactly that full object), or the `GET /api/v1/user/consent` read written by the sign-in / settings reconcile. It SHALL never be a client-side guess. The store SHALL also support `clear()`. A new session (sign-in or sign-up success) clears it so consent never carries over to another account on the same device.

This durable persistence resolves GitHub issue [#198](https://github.com/aditrioka/nearyou-id/issues/198) `mobile-analytics-consent-persist-hardening`: a consent choice acknowledged by the server survives process death, so a consumer reading the snapshot (the analytics tracker, the crash gate) honors the user's last server-acknowledged choice across cold starts. Background retry/queue of a *failed* PATCH remains out of scope — the existing in-screen retry + skip is unchanged; a failed submit simply leaves the last acknowledged snapshot in place (or absent, for a first-run user).

#### Scenario: A consent acknowledged before process death survives a restart

- **GIVEN** a successful submit (onboarding or settings) that persists `{analytics = true, crash = true, ads_personalization = false}` to the durable store
- **WHEN** the app is relaunched (a fresh process reads the durable store, not the same in-memory instance)
- **THEN** `ConsentSnapshotStore.read()` returns `{analytics = true, crash = true, ads_personalization = false}` (the persisted triple, not absent and not the V2 default)

#### Scenario: A first-run user with no submit reads an absent snapshot

- **GIVEN** a fresh install where no consent has been submitted
- **WHEN** `ConsentSnapshotStore.read()` is called
- **THEN** it returns `null` (consumers apply their own safe default — analytics suppressed, crash opt-out-default ON)

#### Scenario: A cleared snapshot reads as absent, durably

- **GIVEN** a durable store holding `{analytics = true, crash = false, ads_personalization = true}`
- **WHEN** `clear()` is called and a fresh store instance (simulating a restart) reads it
- **THEN** `read()` returns `null`

### Requirement: RootRouter re-gates token-bearing users who never completed consent

Because consent lives only in the signup→Home transition, a user who force-quits at `ConsentScreen` (or uses the post-failure skip) holds a valid token and would otherwise reach `HomeScreen` on the next launch with consent bypassed. That bypass was deferred as benign while nothing consumed consent; the consent-gated wrappers (analytics tracker, crash gate, ads gate) have since landed, so `RootRouterScreen` SHALL now re-gate.

On launch, after the token read resolves authenticated, `RootRouterScreen` SHALL read `ConsentSnapshotStore.read()` once. When the snapshot is `null`, it SHALL route via an `onConsentPending` lambda, wired in `appEntryProvider` to `backStack.replaceAll(ConsentRoute)`, instead of `HomeRoute`. A `null` snapshot means no server-acknowledged consent is mirrored on this device. The snapshot is written only by:

- a consent submit `200` (the onboarding `ConsentViewModel` and consent settings);
- the sign-in / settings reconcile, which mirrors the account's server consent. A V2-default read is never written into an EMPTY snapshot: the server cannot tell never-confirmed defaults from confirmed ones, so a never-confirmed account stays re-gated.

Every new session (sign-in or sign-up) first clears the snapshot.

Snapshot presence is the completion flag — no separate `consent_completed_at` field SHALL be introduced. The router itself does not read the server (it has no `ConsentFlow` dependency): the server cannot distinguish never-confirmed defaults from confirmed defaults, so filling the snapshot here would silently satisfy the gate for a same-device skipper.

The rest of the routing contract:

- The re-gated `ConsentRoute` entry is the existing one (`onDone → replaceAll(HomeRoute)`), so the stack holds `[ConsentRoute]` alone and back-press cannot bypass the gate.
- An authenticated user WITH a snapshot routes to `HomeRoute` exactly as before.
- The unauthenticated branch (`SignInRoute`) and the splash/no-decision-before-read contract are unchanged.
- A post-failure skipper never wrote a snapshot and SHALL therefore be re-gated on the next launch — the skip is a non-trapping session affordance, not a durable consent waiver.

This resolves GitHub issue [#199](https://github.com/aditrioka/nearyou-id/issues/199) `mobile-analytics-consent-rootrouter-regate`.

#### Scenario: A token-bearing user without a consent snapshot is re-gated to ConsentRoute

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == true` AND a `ConsentSnapshotStore` whose `read()` returns `null`
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(ConsentRoute)` is invoked (not `HomeRoute`); the visible entry post-route is `ConsentRoute` (the `ConsentScreen` composable), from which `onDone` (a submit `200` or the post-failure skip) routes to `HomeRoute`

#### Scenario: A token-bearing user with a consent snapshot routes to Home unchanged

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == true` AND a `ConsentSnapshotStore` whose `read()` returns a persisted `ConsentSnapshot`
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(HomeRoute)` is invoked; no `ConsentRoute` is interposed

#### Scenario: An unauthenticated user is not consent-gated

- **GIVEN** an `AuthFlow` resolving `isAuthenticated() == false` (regardless of snapshot state)
- **WHEN** the app launches and `RootRouterScreen` resolves the start destination
- **THEN** `backStack.replaceAll(SignInRoute)` is invoked — the consent check never runs on the unauthenticated branch

### Requirement: Onboarding ConsentScreen persists the submitted consent to the durable snapshot

On a successful onboarding consent submit (`PATCH /api/v1/user/consent` → `200`), `ConsentScreen` SHALL persist the submitted triple to the durable `ConsentSnapshotStore` once its PATCH returns `200` (mirroring `ConsentSettingsScreen`), so a user who consents only at onboarding has a durable snapshot for later consumers (the analytics tracker, the crash gate, and settings seeding). The `200` body is the same triple, so the snapshot still mirrors exactly what the server stored. It SHALL persist only on `200` (never on a failed submit), keeping the snapshot a faithful mirror of the last server-acknowledged state — not a client-side guess.

#### Scenario: A successful onboarding submit persists the submitted triple

- **GIVEN** `ConsentScreen` with Analytics toggled ON and a MockEngine responding `200 {"analytics": true, "crash": true, "ads_personalization": false}`
- **WHEN** continue is tapped and the snapshot is read back from the store
- **THEN** the persisted snapshot is `{analytics = true, crash = true, ads_personalization = false}` (the submitted triple the server acknowledged)

#### Scenario: A failed onboarding submit leaves the snapshot unwritten

- **GIVEN** `ConsentScreen` and a MockEngine responding `503`
- **WHEN** continue is tapped and the snapshot is read back
- **THEN** no snapshot was written by this submit (the store retains its prior value, or remains absent for a first-run user)

## ADDED Requirements

### Requirement: A new session clears the consent mirror and sign-in reconciles it from the server

Consent is per account (`users.analytics_consent`); the device snapshot belongs to whoever signed in last. On every new session (sign-in success and sign-up success), `AuthRepository` SHALL clear the snapshot BEFORE persisting the new `TokenPair`, so a process death between the two steps never leaves the new session's tokens beside the previous account's mirror, and so before any consent-gated call. The sign-up `signup_completed` analytics event then sees no snapshot and is suppressed: the new account has not consented yet, so it is dropped rather than tracked under the previous account's consent.

On a successful sign-in (`POST /api/v1/auth/signin` → `200`, `SignInOutcome.Success`), `AuthRepository` SHALL then reconcile the snapshot from the server through `ConsentReconciler` before returning the outcome:

- read `GET /api/v1/user/consent`;
- on success, write the triple to the durable `ConsentSnapshotStore`, EXCEPT a V2-default triple, which is not written into the (just-cleared) empty mirror (see the RootRouter re-gate requirement);
- apply the `crash` value to `CrashReportingController.applyConsent` at once (close the session on a decline, re-init on consent);
- set the crash reporter's user only AFTER the reconcile, so it is attached to the SDK state the account's consent leaves running (#492).

A returning account with non-default consent on a new device or after a reinstall therefore:

- honors its server-side crash decline from sign-in onward, both in the running session and at every later cold start (the `KoinInit` startup gate reads the snapshot);
- lands on Home without a RootRouter re-gate on the next launch.

An account whose server consent is the V2 default is re-gated on its next launch, and the re-gate screen shows its stored values (one confirm).

The reconcile is bounded:

- It SHALL be bounded by a 3-second timeout (`CONSENT_RECONCILE_TIMEOUT`).
- It SHALL run concurrently with the existing RevenueCat identity bind, so the added sign-in wait never exceeds that one budget.
- A failed, non-`200`, or timed-out read SHALL leave the snapshot empty, apply nothing, and still return `SignInOutcome.Success`.

Sign-up SHALL NOT reconcile: it routes to `ConsentScreen`, whose submit writes the snapshot.

#### Scenario: A successful sign-in writes the server consent and applies the crash decline

- **GIVEN** an `AuthRepository` whose sign-in exchange succeeds, a fake `ConsentFlow` read returning `{analytics = false, crash = false, ads_personalization = false}`, an empty `ConsentSnapshotStore`, and a recording crash-consent callback
- **WHEN** `signInWithGoogle()` completes
- **THEN** it returns `SignInOutcome.Success` AND the snapshot store holds `{analytics = false, crash = false, ads_personalization = false}` AND the crash-consent callback received `false`

#### Scenario: A sign-in replaces a snapshot left by another account

- **GIVEN** a snapshot store holding `{analytics = true, crash = true, ads_personalization = true}` and a consent read returning `{analytics = false, crash = false, ads_personalization = true}`
- **WHEN** `signInWithGoogle()` completes
- **THEN** the snapshot store holds `{analytics = false, crash = false, ads_personalization = true}`

#### Scenario: A V2-default account is left re-gate-pending

- **GIVEN** a snapshot store holding another account's `{analytics = true, crash = true, ads_personalization = true}` and a consent read returning the V2 default
- **WHEN** `signInWithGoogle()` completes
- **THEN** `ConsentSnapshotStore.read()` is `null` (cleared at session start, the default not written) AND the crash-consent callback received `true`

#### Scenario: A failed consent read never blocks sign-in and leaves no foreign snapshot

- **GIVEN** a snapshot store holding another account's triple, a successful sign-in exchange, and a consent read that is unavailable (returns `null`)
- **WHEN** `signInWithGoogle()` completes
- **THEN** it returns `SignInOutcome.Success` AND `ConsentSnapshotStore.read()` is `null` AND no crash-consent callback fires

#### Scenario: A hung consent read is abandoned at the timeout, concurrently with the identity bind

- **GIVEN** a successful sign-in exchange, a consent read that never completes, and an identity bind that never completes (virtual time)
- **WHEN** `signInWithGoogle()` runs
- **THEN** it returns `SignInOutcome.Success` after `CONSENT_RECONCILE_TIMEOUT` (3 s of virtual time, not 6 s) AND the snapshot store is empty

#### Scenario: The crash reporter's user is set after the reconcile

- **GIVEN** a successful sign-in exchange, a recording crash reporter, and a consent read whose application is recorded
- **WHEN** `signInWithGoogle()` completes
- **THEN** the crash-consent application is recorded BEFORE `CrashReporter.setUser(sub)`

#### Scenario: Sign-up clears the mirror and does not reconcile

- **GIVEN** a snapshot store holding another account's triple, a successful sign-up exchange, and a fake `ConsentFlow` that counts reads
- **WHEN** `signUp(...)` completes with `SignUpOutcome.Success`
- **THEN** zero consent reads were issued AND `ConsentSnapshotStore.read()` is `null`
