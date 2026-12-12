## 1. Pre-flight

- [x] 1.1 Confirm there is no substrate change:
  - no `gradle/libs.versions.toml` edit, no Flyway migration, no new module;
  - the Dockerfile COPY list and the README module list are unaffected;
  - `kotlinx-datetime` and `kotlin.time.Clock` are already on the `:mobile:app` classpath.
- [x] 1.2 Render mockup frames 1, 4 and 7 and generate their measurement annexes with `dev/scripts/mockup-measure.sh` (never committed). Record every time label in design § Context.

## 2. Resources (`:shared:resources`)

- [x] 2.1 `strings.xml`: add the compact keys, reusing `date_yesterday` for "Kemarin":
  - `time_ago_just_now` ("Baru saja");
  - `time_ago_minutes` ("%1$d mnt");
  - `time_ago_hours` ("%1$d j");
  - `time_ago_days` ("%1$d hr").
- [x] 2.2 `strings.xml`: add the sentence keys:
  - `time_ago_just_now_sentence` ("baru saja");
  - `time_ago_minutes_sentence` ("%1$d menit lalu");
  - `time_ago_hours_sentence` ("%1$d jam lalu");
  - `time_ago_yesterday_sentence` ("kemarin");
  - `time_ago_days_sentence` ("%1$d hari lalu").
- [x] 2.3 `strings.xml`: add `date_day_month` ("%1$d %2$s") and `date_day_month_year` ("%1$d %2$s %3$d").

## 3. Mobile: the formatter (`mobile-design-system`, design D1–D4)

- [x] 3.1 `LocalDateLabel.kt`: add the pure `RelativeAge` sealed type and `relativeAge(instantIso, now, zone)`, implementing the D1 ladder:
  - elapsed rungs first;
  - then `localDaysAgo`, clamped to at least 1;
  - the date rung's year is null in `now`'s local year.
- [x] 3.2 `LocalDateLabel.kt`: add `RelativeAgeForm { COMPACT, SENTENCE }` and `@Composable relativeAgeLabel(instantIso, clock = Clock.System, form = COMPACT)`:
  - `now` comes from a `produceState(clock.now(), clock)` minute tick (`delay(60_000)` loop);
  - a non-instant falls back to `localDateLabel`.
- [x] 3.3 Narrow `relativeDayTimeLabel`'s KDoc to the conversation row (design D5).

## 4. Mobile: call sites (design D6)

- [x] 4.1 `PostIdentity.kt` `PostIdentityText`: use the compact `relativeAgeLabel(createdAtIso)`, and update the KDoc. This covers `PostCard`, `EmbeddedPostCard` and `SearchResultCard`; refresh their KDoc mentions of the date.
- [x] 4.2 `PostDetailReplies.kt` reply row: use the compact `relativeAgeLabel(reply.createdAt)`.
- [x] 4.3 `PostDetailHeader.kt`: the "Diposting dari {city}, {time}" / "Diposting {time}" line and the "Diedit {time}" label use `relativeAgeLabel(…, form = SENTENCE)`.
- [x] 4.4 `NotificationListItems.kt`: the row label uses `relativeAgeLabel(row.createdAt, clock)`, and the KDoc is updated.
- [x] 4.5 Grep check: no `localDateLabel` call remains on a post / reply / notification age path. The remaining `localDateLabel` / `relativeDayTimeLabel` / `relativeDayLabel` / `localTimeLabel` calls are exactly the design Non-Goals set.

## 5. Mobile tests

- [x] 5.1 `RelativeAgeTest` (commonTest, `kotlin.test`, zone `Asia/Jakarta`): one test per ladder scenario in `mobile-design-system` § "Post and notification times render as relative ages":
  - under a minute and future;
  - minute and hour floors;
  - hours win over a crossed midnight;
  - calendar rungs past 24 h;
  - the date rung with and without a year;
  - non-instants → null.

  Test names use camelCase or underscores, with no commas (Kotlin/Native).
- [x] 5.2 `RelativeAgeLabelTest` (Robolectric `runComposeUiTest`, default zone pinned to `Asia/Jakarta` and restored):
  - compact and sentence copy for each rung;
  - the non-instant fallback text;
  - the minute tick with a mutable clock and `mainClock.advanceTimeBy(60_000)` ("1 mnt" → "2 mnt").
- [x] 5.3 `PostCardTest`: the time label is the compact relative age ("18 mnt" for `created_at` 18 min 30 s ago), and no ISO date is shown. Replace the `"2026-05-31"` assertions.
- [x] 5.4 `EmbeddedPostCardTest`: the snapshot time renders as the compact relative age instead of `localDateLabel`.
- [x] 5.5 `PostDetailScreenTest`:
  - "Diposting dari Jakarta Selatan, 2 jam lalu" and "Diposting 2 jam lalu" for a route 2 h 30 s old;
  - the "Diedit …" label renders the sentence form;
  - a reply row renders the compact age.
- [x] 5.6 `NotificationsScreenTest`:
  - the "Kemarin" scenario is renamed and kept;
  - add "a recent row shows 5 mnt", with no `HH.mm` clock text for that row.
- [x] 5.7 Run the existing `ConversationListScreenTest` relative-time test unchanged (chat keeps "09.12" / "Kemarin" / weekday).

## 6. Docs

- [x] 6.1 `docs/03-UX-Design.md`: add the relative-time ladder (compact and sentence forms, the date rung past a week, the per-minute refresh, and the surfaces that keep absolute or chat times) next to the "Diposting dari {city_name}, {relative_time}" line.
- [x] 6.2 `docs/08-Roadmap-Risk.md` § Phase 3: mark the "Relative timestamps" item shipped by this change.

## 7. Verification (pre-archive gates)

- [x] 7.1 Gate (docs/13 §5):
  - `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`;
  - `:mobile:app:testStagingDebugUnitTest :mobile:app:testDevReleaseUnitTest`;
  - `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on this Mac.

  Run under Gradle turns from the orchestrator, with `--no-daemon`.
- [x] 7.2 Review: one general lens (no migration, no security-invariant path). Apply the findings and record `Review findings applied: …` in the PR body.
- [x] 7.3 Local Android E2E against the slot-A local backend. Capture SEBELUM (main APK) and SESUDAH (branch APK) evidence with Indonesian bullets:
  - feed cards;
  - post-detail ("Diposting dari …" + reply rows);
  - the Notifikasi list.

  Evidence goes in the session notes folder and is never committed.
- [x] 7.4 A `stagingDebug` check of the cards and Notifikasi against `api-staging` on the phone (staging slot via the orchestrator).
- [ ] 7.5 At archive: update the Purpose lines of `openspec/specs/mobile-notifications-list/spec.md` (the row label is now a relative age) and of `openspec/specs/mobile-design-system/spec.md` (relative-age labels).
