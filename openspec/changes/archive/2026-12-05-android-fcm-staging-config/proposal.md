## Why

Android push has never worked on staging. `mobile-fcm-token-registration` (PR #250) deliberately did not apply the `com.google.gms.google-services` Gradle plugin (its design D8: the plugin hard-failed the build without a `google-services.json`), and no config file was ever added. With no `FirebaseApp`, `AndroidFcmTokenProvider` returns `null`, so no Android device registers an FCM token: `user_fcm_tokens` on staging is empty, and the shipped backend dispatch (`fcm-push-dispatch`) and device rendering (`mobile-push-message-handling`) have nothing to deliver to. The Android half of #258 was parked in the `apple-paid` lane, although it needs only the Firebase free tier. "Every feature works on staging" (operator direction 2026-10-03, `openspec/project.md` § Mobile-First to Full-Demo Priority) makes this the top staging gap.

## What Changes

- Apply the `com.google.gms.google-services` plugin (declared at 4.4.2 in the catalog, bumped to the current 4.6.0) to `:mobile:app`, with `missingGoogleServicesStrategy = WARN`, so a flavor without a config file still builds (no `FirebaseApp`, token `null`, as today) and the gap shows up in the build log.
- Commit the staging flavor's config at `mobile/app/src/staging/google-services.json`, downloaded from the `nearyou-staging` Firebase project. The Android app `id.nearyou.app.staging` is already registered there, with both signing SHA-1s. The file holds client identifiers only (project number, app id, OAuth client ids, the Android API key), the same class as the already-committed `GOOGLE_SERVER_CLIENT_ID` and Supabase anon key. The API key is restricted to the staging package plus its registered SHA-1s and to the two APIs FCM token issuance uses.
- `dev` gets no config, because it has no Firebase project and talks to a local backend. `production` gets none until the prod Firebase project is provisioned. Both keep building.
- Update stale "operator applies the plugin later" / "operator Firebase config" comments (`mobile/app/build.gradle.kts`, `gradle/libs.versions.toml`, the manifest service comment, the `AndroidFcmTokenProvider` / `FcmTokenProvider` / `IncomingPushHandler` KDoc, the `.gitignore` plist note, `dev/docs/sentry-symbol-upload.md`) and the docs that record the plugin as not applied or Android push as design-only (`docs/09-Versions.md`, now with its own plugin row; `docs/10-Setup-Checklist.md` § Firebase; `docs/04-Architecture.md` § Push Notification Infrastructure).
- Tests: `FirebaseClientConfigTest` (staging carries `google_app_id` + `gcm_defaultSenderId`, other flavors carry neither) and an iOS-deferral negative guard in `FcmPushSourceGuardTest`.
- iOS push (the `GoogleService-Info.plist` wiring, the APNs `.p8` key and entitlement, the NSE) stays in the `apple-paid` lane. It is declared as an explicit deferred requirement, tracked by a narrowed iOS-only issue.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-fcm-token-registration`: the requirement "Code builds and unit-tests without the operator Firebase client config; live verification is gated on it" is RENAMED to "The staging flavor ships the Firebase client config; config-less flavors still build and unit-test" and MODIFIED. The staging Android config now ships in-repo with the plugin applied; config-less flavors and the unit-test surface stay green; the Android live verification is performed. A new requirement, "iOS FCM client config is deferred to the apple-paid lane", holds the iOS remainder as an explicit `apple-paid` deferral with a negative guard, so the apple-paid change has a requirement to MODIFY.
- `mobile-push-message-handling`: the requirement "Push-display code builds, unit-tests, and assembles without the operator Firebase / App-Group config" is RENAMED to "Push-display code builds and unit-tests config-free; flavors without a Firebase config still assemble" and MODIFIED. The `assembleStagingDebug`-without-config clause no longer holds, because staging now carries the config. The config-free build guarantee moves to the flavors without a file and to the unit-test surface.

## Impact

- **Code/config:** `mobile/app/build.gradle.kts`, root `build.gradle.kts` (plugin `apply false`), `gradle/libs.versions.toml` (plugin 4.4.2 → 4.6.0), new `mobile/app/src/staging/google-services.json`, comment/KDoc updates (`AndroidManifest.xml`, `AndroidFcmTokenProvider.kt`, `FcmTokenProvider.kt`, `IncomingPushHandler.kt`, `.gitignore`), tests (`FirebaseClientConfigTest`, `FcmPushSourceGuardTest`, an `IncomingPushHandlerTest` KDoc).
- **Docs:** `docs/04` (push status), `docs/09` (plugin row), `docs/10` (§ Firebase, incl. the production notes), `dev/docs/sentry-symbol-upload.md`.
- **No** backend, admin, schema, or wire change. The backend dispatch (`FIREBASE_ADMIN_SA` = `staging-firebase-admin-sa`, the `firebase-adminsdk-fbsvc@nearyou-staging` SA) and the `POST /api/v1/user/fcm-token` endpoint already ship.
- **GCP (staging, free):** the `apikeys.googleapis.com` service is enabled on `nearyou-staging`, and the "Android key (auto created by Firebase)" key gets an application restriction plus an API restriction. No new project, no billing change.
- **CI:** staging builds (unit tests, `device-run.yml`, `instrumented-test.yml`) now carry the Firebase resources. A Test Lab build signed with the shared staging-debug keystore can obtain a token, while a build signed with a throwaway key gets `null` from the restricted key. Either way the app runs.
- **Issues:** #258 is narrowed to its iOS (`apple-paid`) remainder. Its Android half is closed by this change.
