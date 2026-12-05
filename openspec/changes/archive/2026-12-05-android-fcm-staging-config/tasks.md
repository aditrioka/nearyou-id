## 1. Firebase provisioning (staging, free tier)

- [x] 1.1 Confirm the Firebase project behind `staging-firebase-admin-sa` (`nearyou-staging`, SA `firebase-adminsdk-fbsvc@`) and that the Android app `id.nearyou.app.staging` is registered there with both signing SHA-1s (local debug `9a14ce3e…`, shared staging-debug `e5cc4940…`). Result: already registered, so no new app was needed.
- [x] 1.2 Download the app's `google-services.json` (Firebase Management API `androidApps/{appId}/config`) and confirm it holds client identifiers only.
- [x] 1.3 Enable `apikeys.googleapis.com` on `nearyou-staging` (free) to read the key's restrictions. Result: API-restricted to Firebase's default set, no application restriction.
- [x] 1.4 **HUMAN-REQUIRED (operator):** restrict the "Android key (auto created by Firebase)" (`27794bbc-…`) to package `id.nearyou.app.staging` plus both SHA-1s, and to `firebaseinstallations.googleapis.com` plus `fcmregistrations.googleapis.com`. Done 2026-12-05: the operator asked the agent to apply it, and the agent PATCHed the key (API Keys v2, `updateMask=restrictions`) as the founder account. Read back: the two allowed applications and the two API targets only.

## 2. Build wiring

- [x] 2.1 Apply `alias(libs.plugins.googleServices)` in `:mobile:app` (plus `apply false` in the root `build.gradle.kts`, the existing plugin-classloader convention).
- [x] 2.2 Set `googleServices { missingGoogleServicesStrategy = WARN }` so `dev` / `production` build without a config.
- [x] 2.3 Commit `mobile/app/src/staging/google-services.json`.
- [x] 2.4 Update the stale "operator applies it later" comments (`mobile/app/build.gradle.kts`, `gradle/libs.versions.toml`) and the `AndroidFcmTokenProvider` KDoc.
- [x] 2.5 Docs: the `docs/09-Versions.md` firebase-bom row (plugin now applied), and `docs/10-Setup-Checklist.md` § Firebase (staging `google-services.json` done, prod pending).
- [x] 2.6 Review round 1: bump the plugin 4.4.2 → 4.6.0 (current; first time on the build path) with its own `docs/09` row; fix the remaining "operator Firebase config" comments (manifest service comment, `FcmTokenProvider` / `IncomingPushHandler` KDoc, the iOS pod comment, `dev/docs/sentry-symbol-upload.md`, the `.gitignore` plist note) and the `docs/04` push status (Android client side shipped); record the production-release and auto-init notes on the `docs/10` prod item.

## 3. Tests

- [x] 3.1 Add `FirebaseClientConfigTest` (androidUnitTest, Robolectric). On `staging` it asserts the generated `google_app_id` equals the nearyou-staging app id; on any other flavor it asserts the resource is absent. Run it under both `testStagingDebugUnitTest` and `testDevDebugUnitTest`.
- [x] 3.2 Full mobile JVM suite: `:mobile:app:testStagingDebugUnitTest` green (the registrar / api-client / push-handler suites still pass with the config present).
- [x] 3.3 `./gradlew ktlintCheck detekt :lint:detekt-rules:test` green.
- [x] 3.4 `:mobile:app:assembleDevDebug` and `:mobile:app:assembleProductionDebug` green with the plugin's "google-services.json is missing" warning (the config-less path); `:mobile:app:assembleStagingDebug` green with `processStagingDebugGoogleServices` generating the resources. One-off negative check: the staging config copied to `src/dev/` fails `processDevDebugGoogleServices` with "No matching client found for package name 'id.nearyou.app.dev'" (the plugin's package check).
- [x] 3.5 iOS unaffected: CI `ios-test` lane (`:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`) green. The plugin only hooks AGP variants. Done: `ios-test` green on PR #613 head `7a2d1339`.
- [x] 3.6 `FirebaseClientConfigTest` also asserts `gcm_defaultSenderId` (staging `27815942904`, absent elsewhere); `FcmPushSourceGuardTest` gains the iOS-deferral negative guard: `git ls-files` lists no `GoogleService-Info.plist` under `iosApp/` and the `.gitignore` rule stays (proven to fail on a force-added dummy plist). `FirebaseClientConfigTest` also resolves `app_name`, so its null assertions are not vacuous. `docs/13` mobile recipe gains `testStagingDebugUnitTest`.

## 4. Live verification (staging, emulator with Google Play services)

- [x] 4.1 `stagingDebug` on the `verify36` (google_apis) emulator logs `FirebaseInitProvider: FirebaseApp initialization successful`.
- [x] 4.2 Real "Masuk dengan Google" sign-in, then `POST /api/v1/user/fcm-token` returns `204`, then a `user_fcm_tokens` row exists (`smoketest_adi`, `android`, `app_version 1.0`). It is the first row ever on staging. The backend logs `fcm_token_registered created=true`.
- [x] 4.3 Logout (`POST /auth/logout` with the device token) returns `204` and removes the row.
- [x] 4.4 A second account (`rajin_harimau`) likes and replies on the user's post, and the backend logs `fcm_dispatched platform=android` with an FCM message id for both `post_liked` and `post_replied`.
- [x] 4.5 The notification renders on the device, and tapping it opens the post detail, both warm and from a killed process (screenshots as PR evidence). Run on a fresh `google_apis` AVD: `-read-only` clones of one AVD share the GSF/GCM device id, so FCM delivers to whichever clone holds the connection.
- [x] 4.6 After task 1.4 (key restricted): read the key's restrictions back and confirm token acquisition still succeeds under the narrowed key (the "committed API key is restricted" scenario). Done 2026-12-05 on a fresh AVD with HEAD's `stagingDebug`: after `pm clear`, the Firebase installation registered (`PersistedInstallation` status `REGISTERED`, auth token set) and FCM issued a token (`|T|27815942904|*` in `com.google.android.gms.appid.xml`). The local debug keystore SHA-1 is one of the two allowed. The backend leg (`POST /api/v1/user/fcm-token` → `204`, dispatch, render, tap) uses no API key; it was verified live in 4.2.

## 5. Issue bookkeeping

- [x] 5.1 Narrow #258 to its iOS remainder (`apple-paid` + `deferred`), recording the Android evidence there. Note in the PR whether #197 (live unread badge) / #379 (notification deep-link) gained anything. Done 2026-12-05: #258 retitled to its iOS remainder (labels `follow-up` + `mobile` + `deferred` + `apple-paid`), body rewritten with the iOS hang risk, Android evidence commented; #197 / #379 noted in the PR body.
