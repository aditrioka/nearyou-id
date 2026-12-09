## ADDED Requirements

### Requirement: An Android push receipt records an arrival on the app-wide notification-arrival signal

A commonMain `NotificationArrivalSignal` SHALL be bound as a Koin `single`. It exposes `arrivals: StateFlow<Long>`, a monotonically increasing count of notification pushes received by this process, and `onPushReceived()`, which increments it atomically. This is the docs/11 §2.3 "app-wide fact" shape: a `StateFlow`, never a `Channel` / `SharedFlow` event bus.

The Android `IncomingPushHandler.handle(data)` SHALL invoke `onPushReceived()` exactly once for every push whose `type` is non-blank. It SHALL do so after the render attempt, and independently of whether a notification was displayed: also when notifications are disabled, the preview preference is off, `body_data` is malformed, or the render threw. The server-side notification row exists in every one of these cases.

A push with a blank or missing `type` SHALL NOT record an arrival.

The handler SHALL resolve the signal fail-safe. If Koin is not started (a data push that cold-starts only the messaging service), or the signal is not bound, the record SHALL be a silent no-op. A throwing signal SHALL NOT escape `handle` (the existing never-throw contract of the FCM callback). The record SHALL carry no payload: no actor, target or preview data reaches the signal, and nothing is logged.

#### Scenario: A typed push records exactly one arrival

- **GIVEN** the Android push handler with a recording arrival callback
- **WHEN** `handle` is invoked with a `post_liked` payload
- **THEN** the arrival is recorded exactly once

#### Scenario: The arrival is recorded even when the notification is not displayed

- **GIVEN** the Android push handler with a recording arrival callback AND notifications disabled for the app (or a `chat_message` payload whose `body_data` is not valid JSON)
- **WHEN** `handle` is invoked
- **THEN** the arrival is recorded exactly once AND `handle` does not throw

#### Scenario: A push without a type records nothing

- **WHEN** `handle` is invoked with a payload whose `type` is blank or missing
- **THEN** no arrival is recorded

#### Scenario: A throwing arrival record never escapes the FCM callback

- **GIVEN** the Android push handler whose arrival callback throws
- **WHEN** `handle` is invoked with a valid typed payload
- **THEN** `handle` returns normally (the notification is still rendered)

#### Scenario: The signal counts arrivals as state

- **GIVEN** a fresh `NotificationArrivalSignal` (`arrivals.value == 0`)
- **WHEN** `onPushReceived()` is invoked three times
- **THEN** `arrivals.value == 3`

### Requirement: iOS push-driven badge refresh is deferred to the apple-paid lane

iOS push delivery needs an APNs key and the iOS FCM client config, both in the apple-paid lane ([#258](https://github.com/aditrioka/nearyou-id/issues/258), `docs/08` Open Decision #37). Until that lands, no iOS code SHALL record arrivals on `NotificationArrivalSignal`. The badge on iOS refreshes on construction, on leaving the Notifikasi section and on resume (`mobile-home-tab-host`), but not on a push.

The change that makes iOS push live SHALL MODIFY this requirement to record an arrival from the `UNUserNotificationCenterDelegate` foreground-presentation hook, and SHALL remove the negative guard below.

#### Scenario: No iOS source records notification arrivals yet

- **WHEN** scanning every Kotlin source under `mobile/app/src/iosMain` and every Swift source under `iosApp` outside `Pods/` (comments stripped)
- **THEN** none references `NotificationArrivalSignal` (the deferred iOS hook is not wired ahead of #258)
