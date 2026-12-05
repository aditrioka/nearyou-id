## MODIFIED Requirements

### Requirement: Consent settings initialize from the last-submitted snapshot, falling back to the V2 safe defaults

`ConsentSettingsScreen` SHALL render its first frame from the durable on-device consent snapshot, falling back to the V2 column defaults (**analytics OFF, crash ON, ads OFF**) when no snapshot exists. It SHALL then refresh from the server:

- **First frame.** The snapshot holds the last server-acknowledged triple. It is written on each successful `PATCH` and by the sign-in reconcile (`mobile-analytics-consent`). This gives an instant render with no spinner.
- **Server read.** On entry, its ViewModel SHALL read `GET /api/v1/user/consent` (`analytics-consent-update`) through the reused `ConsentFlow` seam and the app-wide `ConsentReconciler` (the same instance the sign-in reconcile uses).
- **Applying the result.** When the read succeeds AND the user has neither changed a toggle nor started a save since entry, the toggles SHALL take the server values. The reconciler SHALL write them to the snapshot and apply the `crash` value immediately (`CrashReportingController.applyConsent`). So a value changed on another device is reflected.
- **Default read into an empty mirror.** A read equal to the V2 defaults SHALL NOT be written into an EMPTY snapshot, because the snapshot doubles as the RootRouter re-gate's completion flag (`mobile-analytics-consent`). The toggles still show it. A non-empty snapshot is always overwritten.
- **Late result.** When the user has already acted, the read result SHALL be discarded entirely: it neither moves the switches nor overwrites the snapshot, so a newer save is never clobbered by an older read.
- **Failed read.** A failed read (non-`200`, transport error, timeout) SHALL keep the snapshot-seeded state, show no error, and change no state. A terminal `401` stays owned by the shared client's session-expiry path.
- **Save outliving the screen.** A save already in flight when the user leaves the screen SHALL still complete and, on `200`, mirror the submitted triple to the snapshot and the crash gate, unless a new session (sign-in / sign-up) started meanwhile: then it SHALL leave the new account's snapshot and crash gate untouched. A read still in flight when another instance's save is mirrored, or when a session starts, SHALL be discarded.

The persisted snapshot value SHALL always be a server-acknowledged triple: the submitted triple once its `PATCH` returns `200` (the server stores exactly that full object), or the `GET` read. It is never a client-side guess. The initial state SHALL be injectable for testability, not read from wall-clock or platform state. The consent settings ViewModel SHALL expose ONE `StateFlow` UI state projected via `stateIn` (docs/11 §2.2).

#### Scenario: No prior submit → toggles default to analytics OFF, crash ON, ads OFF

- **GIVEN** no persisted consent snapshot on the device AND a consent read that is unavailable
- **WHEN** `ConsentSettingsScreen` is rendered
- **THEN** the toggle state is `analytics = false`, `crash = true`, `ads_personalization = false` (the V2 default) AND no snapshot is written

#### Scenario: A prior submit seeds the toggles from the snapshot

- **GIVEN** a persisted snapshot `{analytics = true, crash = true, ads_personalization = false}` from an earlier successful submit AND a consent read that is unavailable
- **WHEN** `ConsentSettingsScreen` is rendered
- **THEN** the toggles initialize to `analytics = true, crash = true, ads_personalization = false` (the snapshot, not the V2 default)

#### Scenario: The server read replaces the seed when the user has not acted

- **GIVEN** a persisted snapshot `{analytics = false, crash = true, ads_personalization = false}` AND a consent read returning `{analytics = true, crash = false, ads_personalization = true}` (changed on another device) AND a recording crash-consent callback
- **WHEN** the consent settings ViewModel is constructed and the read completes before any user interaction
- **THEN** the toggles show `analytics = true, crash = false, ads_personalization = true` AND the snapshot store now holds that triple AND the crash-consent callback received `false`

#### Scenario: A V2-default read does not fill an empty snapshot

- **GIVEN** no persisted snapshot AND a consent read returning the V2 default `{analytics = false, crash = true, ads_personalization = false}`
- **WHEN** the consent settings ViewModel is constructed and the read completes before any user interaction
- **THEN** the toggles show the V2 default AND `ConsentSnapshotStore.read()` is still `null`

#### Scenario: A read that resolves after the user acted is discarded

- **GIVEN** a consent read that suspends AND a persisted snapshot `{analytics = false, crash = true, ads_personalization = false}`
- **WHEN** the user toggles Analytics ON, or saves (whether the save then succeeds or fails), and only then the read resolves with `{analytics = false, crash = false, ads_personalization = true}`
- **THEN** the toggles still show the user's Analytics ON AND the snapshot store is not overwritten by the read AND no crash-consent callback fires from the read

#### Scenario: A successful submit updates the persisted snapshot

- **GIVEN** `ConsentSettingsScreen` with the user toggling Analytics ON and submitting, the server responding `200`
- **WHEN** the persisted snapshot is read back
- **THEN** the snapshot holds the submitted triple the `200` acknowledged (so a later settings re-entry initializes to it)

#### Scenario: A snapshot written by one instance seeds a freshly reconstructed instance

- **GIVEN** a shared durable on-device snapshot store and a first consent state-holder that submits `{analytics = true, crash = true, ads_personalization = false}` and receives `200`
- **WHEN** a SECOND consent state-holder is constructed from the SAME store (simulating a later app entry / process restart — NOT the same in-memory instance)
- **THEN** the second instance initializes its toggles to `{analytics = true, crash = true, ads_personalization = false}` (read back from the durable store, not the V2 default)

#### Scenario: A save in flight when Settings is left still completes and mirrors the triple

- **GIVEN** a save of `{analytics = false, crash = false, ads_personalization = false}` whose `PATCH` is still in flight
- **WHEN** the user leaves the screen (its ViewModel is cleared) and the `PATCH` then returns `200`
- **THEN** the snapshot holds that triple AND the crash-consent callback received `false`

#### Scenario: A save landing after a new session started leaves the new account's mirror alone

- **GIVEN** a save whose `PATCH` is still in flight
- **WHEN** a new session starts (the mirror is cleared, then the next account's consent is written) and only then the `PATCH` returns `200`
- **THEN** the snapshot still holds the next account's triple AND no crash-consent callback fires from the save

#### Scenario: A read answered before another instance's save landed is discarded

- **GIVEN** a re-entered settings instance whose read is in flight AND an earlier instance that saves `{analytics = false, crash = false, ads_personalization = false}` with `200`
- **WHEN** the read resolves afterwards with an older triple
- **THEN** the snapshot still holds the saved triple
