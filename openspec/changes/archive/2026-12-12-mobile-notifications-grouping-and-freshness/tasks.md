## 1. Pre-flight

- [x] 1.1 Confirm there is no substrate change:
  - no `gradle/libs.versions.toml` edit, no Flyway migration, no new module;
  - the Dockerfile COPY list and the README module list are unaffected;
  - `animateItem`, `requestScrollToItem` and `relativeDayTimeLabel` are already on the `:mobile:app` classpath.
- [x] 1.2 Render mockup frame 4. Generate its measurement annex with `dev/scripts/mockup-measure.sh`; the annex is never committed. Then map each element to theme tokens (design D1–D2).

## 2. Resources (`:shared:resources`)

- [x] 2.1 `strings.xml`: add `notifications_group_new` ("Baru") and `notifications_group_earlier` ("Sebelumnya").
- [x] 2.2 Add the four filled Material glyphs to `drawable/`, with path data byte-copied from google/material-design-icons:
  - `ic_visibility_off.xml`
  - `ic_mode_comment.xml`
  - `ic_chat_bubble.xml`
  - `ic_person_add_filled.xml` (the existing `ic_person_add` is the outlined glyph; frame 4 uses the filled one)

## 3. Mobile: grouping + row anatomy (`mobile-notifications-list`, design D1–D3, D6)

- [x] 3.1 `NotificationsUiState.kt`:
  - `NotificationRow` gains `createdAt` and `iconKind`;
  - add `NotificationIconKind` and the pure `notificationIconKind(type)`;
  - add `NotificationGroupKind`, `NotificationGroup` and the pure `groupNotificationRows(rows)`;
  - `Content.groups` derives from `rows`.
- [x] 3.2 `NotificationsScreen.kt`, `NotificationList`:
  - group header items (`"group:<kind>"` keys, `animateItem`) with one inset divider between groups;
  - no per-row dividers;
  - rows keyed by id with `animateItem`.
- [x] 3.3 `NotificationListItems.kt` (split out of `NotificationsScreen.kt` to stay under the docs/11 §4 ~400-LOC UI cap), `NotificationRowItem` + `NotificationGroupHeader`:
  - `NotificationTypeIcon` (40dp circle, 20dp glyph, token colours per the spec table);
  - `surfaceContainerLow` unread tint;
  - trailing primary dot;
  - `relativeDayTimeLabel(createdAt, clock.now())`, with an injectable `clock` threaded from `NotificationsScreen` and `NotificationsContent`.

## 4. Mobile: STG-45a, prepend pin (`mobile-design-system`, design D4)

- [x] 4.1 Extract the #559 pin from `PostFeedList` into `ui/components/PinToTopOnPrepend.kt`. `PostFeedList` calls it instead of its inline `SideEffect`.
- [x] 4.2 `NotificationList` calls `PinToTopOnPrepend(listState, groups.firstOrNull()?.rows?.firstOrNull()?.id)`.

## 5. Mobile: STG-45b, unread-count reload (`mobile-notifications-list`, design D5)

- [x] 5.1 `NotificationsViewModel.onUnreadCount(count)`:
  - record the first report;
  - reload when the count changed AND exceeds the loaded unread rows;
  - while a load is in flight, set `reloadQueued`; `load()`'s `finally` then runs one trailing reload if the count still exceeds the settled rows.
- [x] 5.2 `NotificationsScreen(unreadCount = …)` plus `LaunchedEffect(viewModel, unreadCount) { viewModel.onUnreadCount(unreadCount) }`.
- [x] 5.3 `AppShellScreen` passes `shellState.unreadCount` to `NotificationsScreen`.

## 6. Mobile tests

- [x] 6.1 `FakeNotificationsFlow`: a public mutable `outcome` plus a `loadGate: CompletableDeferred<Unit>?` that holds `loadFirstPage` open.
- [x] 6.2 `NotificationsUiStateTest` (commonTest):
  - group order and server order;
  - an old unread row sits above newer read rows;
  - an empty group has no header;
  - a row marked read moves to Sebelumnya;
  - `createdAt` is carried;
  - icon-kind mapping, including an unknown type.
- [x] 6.3 `NotificationsViewModelTest` (commonTest), one test per scenario of the unread-count reload requirement:
  - a rise reloads;
  - the first report is only recorded;
  - an unchanged count does not reload;
  - a covered count does not reload;
  - a push after mark-all-read reloads;
  - a rise during a refresh queues one trailing reload;
  - a rise during the initial load queues one trailing reload;
  - a queued reload is skipped when the settled load already holds the rows.
- [x] 6.4 `NotificationsScreenTest` (Robolectric):
  - Baru/Sebelumnya headers;
  - an all-read inbox shows only Sebelumnya;
  - mark-all-read empties Baru into Sebelumnya;
  - type icon containers;
  - the "Kemarin" label;
  - the STG-45a prepend lands in the viewport (unclipped `positionInRoot` at or below the list top);
  - a rising count reloads a stale empty list;
  - an unchanged count on re-entry does not re-fetch.
- [x] 6.5 `AppShellScreenTest`: a badge lit while away reloads the Notifikasi list on entry, so the row shows, the empty copy is absent, and there are 2 loads.
- [x] 6.6 `PinToTopOnPrependSourceGuardTest`: `PostFeedList` and `NotificationsScreen` both call the helper, and neither calls `requestScrollToItem` directly.
- [x] 6.7 Mutation check: drop the `PinToTopOnPrepend` call from `NotificationList`, confirm the STG-45a screen test fails, then restore it. The first version seeded one row and passed without the pin: a list shorter than the viewport scrolls back to fill the space, which hides the anchoring. The test now seeds 20 rows and asserts they overflow; it fails without the pin.

## 7. Docs

- [x] 7.1 `docs/03-UX-Design.md` § In-App Notification List: describe the Baru/Sebelumnya grouping, the per-type icon container, the time label, and the list reloading when the badge count names unread rows the list lacks.
- [x] 7.2 `docs/11-Engineering-Standards.md` §2.3, "Refreshing a screen…": add the shell-owned server-has-more trigger (the unread-count parameter → VM bridge). This registers design D5's trigger kind.

## 8. Verification (pre-archive gates)

- [x] 8.1 Gate (docs/13 §5):
  - `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`;
  - `:mobile:app:testStagingDebugUnitTest :mobile:app:testDevReleaseUnitTest`;
  - `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on this Mac.
- [x] 8.2 Review: one general lens (no migration, no security-invariant path). Apply the findings and record `Review findings applied: …` in the PR body.
- [x] 8.3 Local Android E2E against the slot-A local backend. It ran on the physical phone through `adb reverse`, because the slot-A emulator thrashed under host load. Capture SEBELUM (main APK) and SESUDAH (branch APK) evidence of:
  - the grouped list with icon containers;
  - a pull-to-refresh whose new row lands in view;
  - a lit badge opening onto a fresh list.

  Evidence goes in the session notes folder and is never committed.
- [x] 8.4 Staging-pointed `stagingDebug` check of the grouping visuals against `api-staging` (staging slot or phone per orchestrator). Done on the phone: the branch build shows Baru (unread) above Sebelumnya (read) on real staging data, and main showed the stale lit-badge list.
- [x] 8.5 At archive: update the Purpose line of `openspec/specs/mobile-notifications-list/spec.md` to mention the grouped frame-4 list and the unread-count reload.
