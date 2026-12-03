## RENAMED Requirements

- FROM: `### Requirement: Push-display code builds, unit-tests, and assembles without the operator Firebase / App-Group config`
- TO: `### Requirement: Push-display code builds and unit-tests config-free; flavors without a Firebase config still assemble`

## MODIFIED Requirements

### Requirement: Push-display code builds and unit-tests config-free; flavors without a Firebase config still assemble

The push-display code SHALL build and unit-test green without depending on any Firebase client config, APNs `.p8`, or the iOS App-Group / NSE Xcode setup (the PR #250 precedent). Every Android flavor that ships no `google-services.json` (`dev`, `production`) SHALL build green: CI's per-variant unit-test tasks run each flavor's `process<Variant>GoogleServices` step, which only warns about the missing file. The `staging` flavor ships its config, so `assembleStagingDebug` builds with a `FirebaseApp` and the SDK invokes `onMessageReceived` for real staging pushes. Absent a config, `onMessageReceived` is never invoked by the SDK and the iOS NSE / delegate stay inert. The handler logic is exercised directly by unit tests in either case. The vendor-isolation guard test (`FcmPushSourceGuardTest` or its successor) SHALL be extended to assert that no Firebase / platform-notification import leaks into commonMain. Android `POST_NOTIFICATIONS` SHALL be declared in the manifest, but the runtime-permission **prompt** SHALL NOT be added here (it is owned by the chat surface, #257).

#### Scenario: Build and unit tests are green config-free

- **WHEN** the module is built and unit-tested for a flavor without any Firebase / App-Group config present (`dev`)
- **THEN** the build and unit tests pass AND the commonMain source contains no Firebase / `UserNotifications` / `NotificationCompat` import (vendor isolation holds)

#### Scenario: Manifest declares the permission but ships no runtime prompt

- **WHEN** inspecting this change's diff
- **THEN** the Android manifest declares `android.permission.POST_NOTIFICATIONS` AND no in-app `POST_NOTIFICATIONS` runtime-prompt flow is added (the prompt remains the chat surface's, #257)

#### Scenario: No PII / id / preview / token reaches a log sink

- **GIVEN** the push-display source under `androidMain` push + the iOS delegate/NSE
- **WHEN** the display + tap-routing paths are exercised
- **THEN** no log sink receives `actor_user_id`, `target_id`, `conversation_id`, the message `preview`/content, or the raw FCM token (a guard mirroring the shipped token-log guard in `mobile-fcm-token-registration` — prose alone is insufficient)
