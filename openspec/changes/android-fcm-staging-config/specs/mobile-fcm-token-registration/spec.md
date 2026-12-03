## MODIFIED Requirements

### Requirement: Code builds and unit-tests without the operator Firebase client config; live verification is gated on it

The registrar, provider interface, api client, and their fakes SHALL build and pass unit tests without depending on any Firebase client config. The commonTest surface uses `FakeFcmTokenProvider` and a Ktor `MockEngine`-backed api client and depends on no live Firebase initialization, whether or not the variant's `google-services.json` is present.

The `:mobile:app` module SHALL apply the `com.google.gms.google-services` Gradle plugin with `missingGoogleServicesStrategy = WARN`. A flavor with no `google-services.json` therefore builds and runs with no `FirebaseApp` (`currentToken()` returns `null`, which maps to `NoTokenAvailable`) instead of failing the build, and the build log names the missing file.

The **staging** flavor SHALL ship its Firebase Android client config in the repository at `mobile/app/src/staging/google-services.json`, so every staging build (local, CI, Test Lab) carries the `FirebaseApp` resources. The config is the `nearyou-staging` Firebase project's `id.nearyou.app.staging` app and holds client identifiers only: no service-account key or other secret. Its API key is restricted to that package plus its registered signing SHA-1s, and to the token-issuance APIs (`firebaseinstallations.googleapis.com`, `fcmregistrations.googleapis.com`). The `dev` flavor (local backend, no Firebase project) and the `production` flavor (Firebase project not yet provisioned) ship no config.

Android live end-to-end verification SHALL be recorded as manual-verification evidence, not a blocking automated gate. The chain is: a real staging sign-in produces a device token, the registration returns `204`, a `user_fcm_tokens` row appears, and a backend-dispatched push is rendered and tapped through.

**Deferred iOS layer (`docs/12-Integration-Contracts.md` §3.1, blocker category (d) `apple-paid`).** iOS token acquisition needs an APNs device token, which needs the paid Apple Developer Program (the APNs `.p8` auth key plus the push entitlement). When the apple-paid lane lands, the iOS app target SHALL bundle a `GoogleService-Info.plist` for each scheme and carry the APNs entitlement, so `IosFcmTokenProvider.currentToken()` returns a real token that registers with `platform = "ios"`. Until then no `GoogleService-Info.plist` is bundled (it stays git-ignored) and `IosFcmTokenProvider.currentToken()` returns `null`. Tracked by [#258](https://github.com/aditrioka/nearyou-id/issues/258) (narrowed to its iOS remainder).

#### Scenario: The unit-test surface needs no Firebase config

- **WHEN** the mobile unit tests run, for a variant with or without a `google-services.json`
- **THEN** the `FcmTokenRegistrar` / `FcmTokenApiClient` tests pass (they exercise fakes + `MockEngine`, never live Firebase)

#### Scenario: A flavor without a config still builds and has no FirebaseApp resources

- **WHEN** `:mobile:app:assembleDevDebug` runs (no `google-services.json` exists for `dev`)
- **THEN** the build succeeds AND the build log carries the plugin's "google-services.json is missing" warning AND the `dev` variant has no generated `google_app_id` string resource

#### Scenario: The staging build carries the staging Firebase app

- **WHEN** the `stagingDebug` variant is built and its resources are inspected
- **THEN** the generated `google_app_id` string resource equals `1:27815942904:android:fafa5745e229068c42790d` (the `nearyou-staging` app for `id.nearyou.app.staging`) AND a config whose `client` entries do not match the variant's package fails the build (the plugin's own check)

#### Scenario: Live Android registration and delivery on staging (manual evidence)

- **GIVEN** a `stagingDebug` build, signed with a registered key, on a Google-Play-services device
- **WHEN** the user signs in with Google against `api-staging.nearyou.id`, and a second account then likes that user's post
- **THEN** `POST /api/v1/user/fcm-token` returns `204` AND a `user_fcm_tokens` row with `platform = 'android'` exists for that user AND the backend logs `fcm_dispatched` AND the device renders the like notification AND tapping it opens that post's detail

#### Scenario: iOS stays config-free until the apple-paid lane (negative guard)

- **WHEN** the iOS app target is built from the repository
- **THEN** no `GoogleService-Info.plist` is bundled (the path is git-ignored) AND `IosFcmTokenProvider.currentToken()` yields `null`, which the registrar maps to `NoTokenAvailable` without issuing a request (the existing iOS-denied chain scenario)
