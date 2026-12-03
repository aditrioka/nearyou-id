## Context

The push loop ships end to end in code: the backend (`fcm-push-dispatch`, `:infra:fcm`, Cloud Run staging binding `FIREBASE_ADMIN_SA`), token registration (`mobile-fcm-token-registration`) and device rendering plus tap routing (`mobile-push-message-handling`). The one missing piece is the Android Firebase client config. Without it, `FirebaseInitProvider` finds no `google_app_id` resource, no `FirebaseApp` exists, and `AndroidFcmTokenProvider.currentToken()` returns `null`. `mobile-fcm-token-registration` design D8 left the plugin unapplied because, with the plugin's default `ERROR` strategy, a missing file fails `process<Variant>GoogleServices`, which would have broken CI for every flavor.

Facts established at proposal time (2026-12-03):

- The Firebase project behind `staging-firebase-admin-sa` is GCP `nearyou-staging` (project number 27815942904); the admin SA is `firebase-adminsdk-fbsvc@nearyou-staging`.
- The Android app `id.nearyou.app.staging` is already registered there (`1:27815942904:android:fafa5745e229068c42790d`) with two SHA-1s: `9a14ce3e…`, the operator's local debug keystore, and `e5cc4940…`, the shared staging-debug keystore that `scripts/_gcloud_lib.sh` materialises for CI and cloud sessions. So no registration is needed.
- Its auto-created API key was API-restricted to Firebase's default set, with no application restriction.
- `user_fcm_tokens` on staging had zero rows.

**Layers (docs/12):** mobile only. The backend wire contract (`POST /api/v1/user/fcm-token`, the data-only Android payload) and dispatch already ship. Admin has no surface for push tokens. No layer of an existing capability is newly split: the iOS remainder was already deferred by #250 and is re-declared here as an explicit `apple-paid` (§3.1, category d) requirement.

**Standards conformance (docs/11):** no Pattern-Registry concern is touched. This is build configuration under the existing "all plugin versions in `libs.versions.toml`" rule; the plugin was already pinned. Vendor confinement is unchanged: the Firebase SDK import stays in `androidMain`/`iosMain`, enforced by `FcmPushSourceGuardTest`.

## Goals / Non-Goals

**Goals:**

- A `stagingDebug` build on a Play-services device obtains an FCM token and registers it (a `user_fcm_tokens` row). A real backend-dispatched push renders, and tapping it deep-links to the target.
- Flavors without a config (`dev`, `production`) and every unit-test task build exactly as before.
- No secret is committed, and the committed key is restricted per Google's guidance.

**Non-Goals:**

- iOS push: `GoogleService-Info.plist` wiring, the APNs key and entitlement, and the NSE stay in the `apple-paid` lane.
- A `dev`-flavor Firebase app. `dev` targets a local backend with no Firebase Admin credentials, so a token could never be dispatched to.
- A production Firebase project. It does not exist yet, and creating one is a pre-launch provisioning step.
- The contextual `POST_NOTIFICATIONS` prompt, which already ships with the chat surface (#257).

## Decisions

**D1. Apply the plugin with `missingGoogleServicesStrategy = WARN` (not per-flavor plugin application, not a manual `FirebaseOptions` init).**
The plugin (4.4.x) exposes `googleServices { missingGoogleServicesStrategy = ERROR | WARN | IGNORE }`, which was verified in the 4.4.3 plugin source: `GoogleServicesTask.action()` returns early on `WARN`/`IGNORE` without generating resources. That removes D8's original blocker with one line.
- *Alternative: hand-written `src/staging/res/values/firebase.xml` string resources, no plugin.* This also works, since `FirebaseInitProvider` only reads resources. It was rejected because it forks the console's canonical artefact: every console-side change (a new SHA-1, an OAuth client, a key rotation) would then need a hand translation instead of a file drop. The production flavor will also want the same drop-in path.
- *Alternative: manual `FirebaseApp.initializeApp(context, FirebaseOptions)` from `BuildConfig` fields.* This adds init code and an ordering concern versus `FirebaseInitProvider`, for no gain.
- *`WARN` over `IGNORE`:* a production build without a config should say so in its log rather than silently ship push-less. `ERROR` cannot be used because the setting is global, not per variant.

**D2. Commit the staging `google-services.json`, not CI-injected.**
The file contains only client identifiers. Firebase documents Firebase API keys as project identifiers, not secrets, with access controlled by IAM, Security Rules and App Check. This matches the repo's existing posture for the committed `GOOGLE_SERVER_CLIENT_ID` and the Supabase anon key (CLAUDE.md § Public repository posture). Committing keeps every path green with zero secret plumbing: local builds, `device-run.yml`, `instrumented-test.yml`, cloud sessions and the unit-test lane. CI injection would need a new Secret Manager slot plus edits to three workflows and the cloud setup script, and every un-injected build would silently lose push.
- *Mitigation (Google guidance):* restrict the Android key to `id.nearyou.app.staging` plus its two registered SHA-1s, and to the APIs token issuance calls: `firebaseinstallations.googleapis.com` and `fcmregistrations.googleapis.com`. The FCM send path uses the server-side Admin SA, never this key.
- *Contrast with iOS:* `.gitignore` keeps the iOS `GoogleService-Info.plist` out of the repo. That decision is untouched here because iOS is out of scope. If the apple-paid lane revisits it, D2's reasoning applies equally.
- verified 2026-12-03: Firebase "Learn about using and managing API keys for Firebase" (keys identify, they don't authorize; restrict to the APIs used) and the Firebase security checklist.

**D3. Staging only.** See Non-Goals: `dev` has no deliverable backend, and production has no project yet. Both remain on the config-free path, which is exactly the guarantee the modified requirements keep.

## Risks / Trade-offs

- [The narrow API list could omit an endpoint the Android SDK calls, so `getToken()` fails] → The live verification runs against the restricted key. If it fails, widen `apiTargets` to the next needed Firebase API and re-verify; the application restriction stays.
- [CI or Test Lab builds signed with a throwaway debug key fail the key's SHA-1 check, so no token] → This is benign: the provider returns `null`, which is today's behaviour. The shared staging-debug keystore (`e5cc4940…`) is one of the allowed SHA-1s, so keystore-fetching CI paths still get tokens.
- [Someone drops a service-account JSON at the config path] → The plugin rejects it: the plugin requires a `client` entry matching the variant's package name and fails the build otherwise. The wrong file cannot ship silently.
- [A staging device token now exists in staging data] → Synthetic staging data only (docs/04). The token is a device-addressed credential that is already never logged (`mobile-fcm-token-registration` § raw token never logged).

## Migration Plan

This is a build-config change; no data migration. Rollback means reverting the PR: the app goes back to `null` tokens. Device tokens already registered go stale harmlessly, because the backend's on-send UNREGISTERED handling deletes them.
