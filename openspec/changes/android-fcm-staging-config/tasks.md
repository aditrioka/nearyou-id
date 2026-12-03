## 1. Firebase provisioning (staging, free tier)

- [x] 1.1 Confirm the Firebase project behind `staging-firebase-admin-sa` (`nearyou-staging`, SA `firebase-adminsdk-fbsvc@`) and that the Android app `id.nearyou.app.staging` is registered there with both signing SHA-1s (local debug `9a14ce3e…`, shared staging-debug `e5cc4940…`). Result: already registered, so no new app was needed.
- [x] 1.2 Download the app's `google-services.json` (Firebase Management API `androidApps/{appId}/config`) and confirm it holds client identifiers only.
- [x] 1.3 Enable `apikeys.googleapis.com` on `nearyou-staging` (free) to read the key's restrictions. Result: API-restricted to Firebase's default set, no application restriction.
- [ ] 1.4 **HUMAN-REQUIRED (operator):** restrict the "Android key (auto created by Firebase)" (`27794bbc-…`) to package `id.nearyou.app.staging` plus both SHA-1s, and to `firebaseinstallations.googleapis.com` plus `fcmregistrations.googleapis.com`. The agent's PATCH was classifier-blocked; the exact `gcloud services api-keys update` command is in the PR body.

## 2. Build wiring

- [x] 2.1 Apply `alias(libs.plugins.googleServices)` in `:mobile:app` (plus `apply false` in the root `build.gradle.kts`, the existing plugin-classloader convention).
- [x] 2.2 Set `googleServices { missingGoogleServicesStrategy = WARN }` so `dev` / `production` build without a config.
- [x] 2.3 Commit `mobile/app/src/staging/google-services.json`.
- [x] 2.4 Update the stale "operator applies it later" comments (`mobile/app/build.gradle.kts`, `gradle/libs.versions.toml`) and the `AndroidFcmTokenProvider` KDoc.
- [x] 2.5 Docs: the `docs/09-Versions.md` firebase-bom row (plugin now applied), and `docs/10-Setup-Checklist.md` § Firebase (staging `google-services.json` done, prod pending).

## 3. Tests

- [x] 3.1 Add `FirebaseClientConfigTest` (androidUnitTest, Robolectric). On `staging` it asserts the generated `google_app_id` equals the nearyou-staging app id; on any other flavor it asserts the resource is absent. Run it under both `testStagingDebugUnitTest` and `testDevDebugUnitTest`.
- [ ] 3.2 Full mobile JVM suite: `:mobile:app:testStagingDebugUnitTest` green (the registrar / api-client / push-handler suites still pass with the config present).
- [ ] 3.3 `./gradlew ktlintCheck detekt :lint:detekt-rules:test` green.
- [x] 3.4 `:mobile:app:assembleDevDebug` green with the plugin's "google-services.json is missing" warning (the config-less path); `:mobile:app:assembleStagingDebug` green with `processStagingDebugGoogleServices` generating the resources.
- [ ] 3.5 iOS unaffected: CI `ios-test` lane (`:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`) green. The plugin only hooks AGP variants.

## 4. Live verification (staging, emulator with Google Play services)

- [x] 4.1 `stagingDebug` on the `verify36` (google_apis) emulator logs `FirebaseInitProvider: FirebaseApp initialization successful`.
- [x] 4.2 Real "Masuk dengan Google" sign-in, then `POST /api/v1/user/fcm-token` returns `204`, then a `user_fcm_tokens` row exists (`smoketest_adi`, `android`, `app_version 1.0`). It is the first row ever on staging. The backend logs `fcm_token_registered created=true`.
- [x] 4.3 Logout (`POST /auth/logout` with the device token) returns `204` and removes the row.
- [x] 4.4 A second account (`rajin_harimau`) likes and replies on the user's post, and the backend logs `fcm_dispatched platform=android` with an FCM message id for both `post_liked` and `post_replied`.
- [ ] 4.5 The notification renders on the device, and tapping it opens the post detail (screenshots as PR evidence).
- [ ] 4.6 After task 1.4 (key restricted): re-run 4.2 and confirm token acquisition still succeeds under the narrowed key.

## 5. Issue bookkeeping

- [ ] 5.1 Narrow #258 to its iOS remainder (`apple-paid` + `deferred`), recording the Android evidence there. Note in the PR whether #197 (live unread badge) / #379 (notification deep-link) gained anything.
