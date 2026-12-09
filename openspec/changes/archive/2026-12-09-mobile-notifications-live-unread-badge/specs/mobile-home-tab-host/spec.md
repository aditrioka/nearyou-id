## MODIFIED Requirements

### Requirement: The Notifikasi section hosts the notifications surface with an unread badge on its nav item

The Notifikasi bottom-nav item SHALL render an unread **badge** (Material 3 `Badge` on the `NavigationBarItem`) when the caller has unread notifications, sourced from `GET /api/v1/notifications/unread-count` (`{ count }`). The badge is shown only when `count > 0`. A failed or absent read SHALL leave the current count unchanged (the count starts at 0, so a failed first read shows no badge, never an error). Activating the Notifikasi section SHALL render the `NotificationsScreen` (owned by `mobile-notifications-list`) as the section body. The badge `contentDescription` SHALL be sourced via `stringResource`.

The count SHALL be owned by the HomeRoute-scoped `AppShellViewModel`, which SHALL read it at each of these triggers and no others:

- once at construction (shell composition);
- once when the user leaves the Notifikasi section (having likely read some);
- once for each **push arrival** observed on the app-wide `NotificationArrivalSignal` (`mobile-push-message-handling`), excluding the value current at construction. Arrivals that land while a read is in flight conflate to at most one trailing read;
- once for each **`ON_RESUME`** the shell forwards (`LifecycleEventEffect`, the docs/11 §2.3 silent re-read), excluding the first resume after construction. That covers a foreground return, the return from a root-stack overlay, and a rotation.

Each trigger SHALL re-read the server count; the shell SHALL NOT derive the count locally (no `count + 1` on a push). The badge SHALL NOT be polled: no timer, repeating delay or polling loop backs it.

#### Scenario: Unread badge shows when count > 0 and hides at zero

- **GIVEN** the unread-count source yields `count = 4`
- **THEN** the Notifikasi nav item renders an unread badge; AND **WHEN** the source yields `count = 0` the badge is absent

#### Scenario: A failed re-read keeps the current count

- **GIVEN** an `AppShellViewModel` whose construction read yielded `count = 2`
- **WHEN** the source then fails (no count) AND a re-read is triggered
- **THEN** the count was read again AND `uiState.unreadCount == 2` AND the badge is still shown

#### Scenario: Notifikasi section renders the notifications surface

- **WHEN** the Notifikasi section is selected in the composed shell
- **THEN** the shell body renders the `NotificationsScreen` (a node matching `stringResource(Res.string.notifications_title)`)

#### Scenario: A push arrival re-reads the count while the shell is alive

- **GIVEN** an `AppShellViewModel` constructed over a fake unread-count source yielding `count = 1` and an arrival signal at value 0
- **WHEN** the source then yields `count = 3` AND the signal records one arrival
- **THEN** the unread count was read exactly twice (construction + the arrival) AND `uiState.unreadCount == 3` AND the badge is shown

#### Scenario: The arrival value current at construction does not trigger a second read

- **GIVEN** an arrival signal that has already recorded 5 arrivals before the VM is constructed
- **WHEN** the `AppShellViewModel` is constructed over it
- **THEN** the unread count was read exactly once (the construction read)

#### Scenario: A burst of arrivals during an in-flight read costs at most one trailing read

- **GIVEN** an `AppShellViewModel` whose arrival-triggered read is suspended in flight
- **WHEN** the signal records 10 further arrivals before that read completes, and then it completes
- **THEN** the unread count was read at most once more after the in-flight read (not 10 times)

#### Scenario: The first resume is skipped and later resumes re-read

- **GIVEN** an `AppShellViewModel` that has completed its construction read
- **WHEN** `onResumed()` is invoked once
- **THEN** no additional read happens; AND **WHEN** `onResumed()` is invoked again **THEN** the count is read once more

#### Scenario: The composed shell re-reads the count on a lifecycle resume

- **GIVEN** the shell composed in a resumed host with an unread-count fake
- **WHEN** the host lifecycle moves to `STARTED` and back to `RESUMED` (a background → foreground return)
- **THEN** the fake's unread count was read exactly once more than after the initial composition

#### Scenario: The badge is never polled

- **WHEN** inspecting the `AppShellViewModel` and `AppShellScreen` sources (comments stripped)
- **THEN** neither contains a polling loop (`while (`), a repeating `delay(`, or a `Timer`
