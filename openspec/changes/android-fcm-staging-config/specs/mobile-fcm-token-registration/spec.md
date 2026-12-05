## RENAMED Requirements

- FROM: `### Requirement: Code builds and unit-tests without the operator Firebase client config; live verification is gated on it`
- TO: `### Requirement: The staging flavor ships the Firebase client config; config-less flavors still build and unit-test`

## MODIFIED Requirements

### Requirement: The staging flavor ships the Firebase client config; config-less flavors still build and unit-test

The registrar, provider interface, api client, and their fakes SHALL build and pass unit tests without depending on any Firebase client config. The commonTest surface uses `FakeFcmTokenProvider` and a Ktor `MockEngine`-backed api client and depends on no live Firebase initialization, whether or not the variant's `google-services.json` is present.

The `:mobile:app` module SHALL apply the `com.google.gms.google-services` Gradle plugin with `missingGoogleServicesStrategy = WARN`. A flavor with no `google-services.json` therefore builds and runs with no `FirebaseApp` (`currentToken()` returns `null`, which maps to `NoTokenAvailable`) instead of failing the build, and the build log names the missing file.

The **staging** flavor SHALL ship its Firebase Android client config in the repository at `mobile/app/src/staging/google-services.json`, so every staging build (local, CI, Test Lab) carries the `FirebaseApp` resources. The config is the `nearyou-staging` Firebase project's `id.nearyou.app.staging` app (the separate per-environment Firebase project, `docs/04-Architecture.md` § staging) and holds client identifiers only: no service-account key or other secret. Its API key is restricted to that package plus its registered signing SHA-1s, and to the token-issuance APIs (`firebaseinstallations.googleapis.com`, `fcmregistrations.googleapis.com`). The `dev` flavor (local backend, no Firebase project) and the `production` flavor (Firebase project not yet provisioned) ship no config.

Android live end-to-end verification SHALL be recorded as manual-verification evidence, not a blocking automated gate. The chain is: a real staging sign-in produces a device token, the registration returns `204`, a `user_fcm_tokens` row appears, and a backend-dispatched push is rendered and tapped through.

#### Scenario: The unit-test surface needs no Firebase config

- **WHEN** the mobile unit tests run, for a variant with or without a `google-services.json`
- **THEN** the `FcmTokenRegistrar` / `FcmTokenApiClient` tests pass (they exercise fakes + `MockEngine`, never live Firebase)

#### Scenario: A flavor without a config still builds and has no FirebaseApp resources

- **WHEN** `:mobile:app:assembleDevDebug` runs (no `google-services.json` exists for `dev`)
- **THEN** the build succeeds AND the build log carries the plugin's "google-services.json is missing" warning AND the `dev` variant has no generated `google_app_id` or `gcm_defaultSenderId` string resource

#### Scenario: The staging build carries the staging Firebase app

- **WHEN** the `stagingDebug` variant is built and its resources are inspected
- **THEN** the generated `google_app_id` string resource equals `1:27815942904:android:fafa5745e229068c42790d` (the `nearyou-staging` app for `id.nearyou.app.staging`) AND `gcm_defaultSenderId` equals `27815942904` AND the build succeeding shows the config's `client` entry matches `id.nearyou.app.staging` (the plugin rejects a config with no client for the variant's package)

#### Scenario: The committed API key is restricted (manual evidence)

- **WHEN** the operator reads the restrictions of the key in `mobile/app/src/staging/google-services.json` (`gcloud services api-keys describe` on `nearyou-staging`)
- **THEN** its Android application restriction lists only `id.nearyou.app.staging` with the two registered SHA-1s AND its API targets are only `firebaseinstallations.googleapis.com` and `fcmregistrations.googleapis.com` AND a fresh `stagingDebug` install signed with a registered key still registers its Firebase installation and obtains an FCM token under that restriction

#### Scenario: Live Android registration and delivery on staging (manual evidence)

- **GIVEN** a `stagingDebug` build, signed with a registered key, on a Google-Play-services device
- **WHEN** the user signs in with Google against `api-staging.nearyou.id`, and a second account then likes that user's post
- **THEN** `POST /api/v1/user/fcm-token` returns `204` AND a `user_fcm_tokens` row with `platform = 'android'` exists for that user AND the backend logs `fcm_dispatched` AND the device renders the like notification AND tapping it opens that post's detail

## ADDED Requirements

### Requirement: iOS FCM client config is deferred to the apple-paid lane

Only the Android staging Firebase client config ships. The iOS layer is deferred under `docs/12-Integration-Contracts.md` §3.1, blocker category (d) `apple-paid`: iOS token acquisition needs an APNs device token, which needs the paid Apple Developer Program (the APNs `.p8` auth key plus the push entitlement). Until that lane lands, no `GoogleService-Info.plist` SHALL be committed to the repository (the `iosApp/**/GoogleService-Info.plist` path stays git-ignored; an operator may still place one locally for iOS Google Sign-In per `dev/docs/google-cloud-oauth-clients.md`), and with no configured `FirebaseApp` and no APNs entitlement `IosFcmTokenProvider` yields no token, so the registrar issues no iOS registration. When the apple-paid lane lands, its change SHALL MODIFY this requirement: the iOS app target bundles a `GoogleService-Info.plist` for each scheme and carries the APNs entitlement, so `IosFcmTokenProvider.currentToken()` returns a real token that registers with `platform = "ios"`; its live end-to-end verification is recorded as manual-verification evidence, as for Android. The remainder is tracked by [#258](https://github.com/aditrioka/nearyou-id/issues/258), narrowed to iOS and labelled `follow-up` + `apple-paid` + `deferred`.

#### Scenario: Android ships its config while iOS stays config-free (current state)

- **WHEN** the repository is inspected
- **THEN** `mobile/app/src/staging/google-services.json` is tracked AND no `GoogleService-Info.plist` is tracked under `iosApp/` (only the `.template` placeholder)

#### Scenario: The iOS config path stays git-ignored and the iOS token stays null (negative guard)

- **WHEN** the push source guard test (`FcmPushSourceGuardTest`) and the registrar tests run
- **THEN** `git ls-files` lists no `GoogleService-Info.plist` under `iosApp/` AND `.gitignore` still carries the `iosApp/**/GoogleService-Info.plist` rule AND a provider yielding `null` maps to `NoTokenAvailable` without issuing a registration request (the existing iOS-denied chain scenario)

#### Scenario: The deferral is tracked

- **WHEN** looking up the iOS remainder
- **THEN** GitHub issue #258 is open, scoped to the iOS layer, and labelled `follow-up` + `apple-paid` + `deferred`
