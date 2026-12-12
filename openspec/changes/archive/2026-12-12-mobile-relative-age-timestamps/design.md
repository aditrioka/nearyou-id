## Context

Today every post time and notification time goes through one of two helpers in `ui/components/LocalDateLabel.kt`:

- `localDateLabel(iso)` renders the device-local calendar date ("2026-05-31"). It is used by the post card identity line (`PostIdentityText`, shared by `PostCard`, `EmbeddedPostCard` and `SearchResultCard`), by the post-detail reply rows, and by the post-detail "Diposting dari {city}, {date}" and "Diedit {date}" lines.
- `relativeDayTimeLabel(iso, now)` renders the conversation-list idiom: the clock time today, "Kemarin" yesterday, the short weekday within a week, then the date. It is used by the conversation list (mockup frame 2) and, since STG-4 (#654), by the Notifikasi rows.

The mockups draw relative ages instead (measured with `dev/scripts/mockup-measure.sh`):

| Frame | Element | Text |
|---|---|---|
| 1 · Beranda | card meta line | "@raka.jkt · 5 mnt", "· 18 mnt", "· 32 mnt" |
| 3 · Profil | post card | "@arya.ngrh · 2 j" |
| 4 · Notifikasi | `.when` under each row | "2 j", "5 mnt", "20 mnt", "1 j", "3 j", "Kemarin", "Kemarin", "2 hr" |
| 5 · Ruang chat | embedded post card | "@dewi.kuliner · 18 mnt" |
| 7 · Detail postingan | reply rows | "· 25 mnt", "· 18 mnt", "· 10 mnt" |
| 2 · Pesan | conversation trail | "09.12", "08.45", "Kemarin", "Sel" (clock / day, not an age) |
| 7 · Detail postingan | header `.loc` line | "09.36 · 11 Jun 2026" (absolute) |

Docs and specs:
- `docs/03` § UX Copy Strategy fixes the post-detail line as "Diposting dari {city_name}, {relative_time}".
- `docs/02` § Post Editing and `mobile-post-editing` fix "Diedit [relative time]".
- `docs/08` § Phase 3 tracks "Relative timestamps" (`mobile-timeline-relative-timestamp`) for the timeline and post-detail cards.
- `mobile-post-card`, `mobile-post-detail` and `mobile-search` each carry a "relative formatting stays deferred" note pointing at that item.

Constraints:
- Strings come only from CMP Resources, in single-language Bahasa Indonesia (`mobile-design-system`).
- Kotlin/Native rejects commas in backtick test names.
- No wire change: every surface already carries an ISO-8601 `created_at` / `edited_at`.

## Goals / Non-Goals

**Goals:**
- One ladder, one place: a pure `relativeAge` that is unit-testable in commonTest with an injected `now`, plus one composable mapping to copy.
- Mockup-exact compact labels on cards, reply rows and notification rows.
- Readable copy where a time sits inside a sentence ("Diposting dari …", "Diedit …").
- A label that stays correct while the screen stays open.

**Non-Goals:**
- **The chat time contracts.** The conversation-list trail (frame 2), the thread day chips and the bubble times (frame 5) are clock and day labels, not ages. They keep `relativeDayTimeLabel`, `relativeDayLabel` and `localTimeLabel`.
- **Absolute deadlines and history dates.** These keep `localDateLabel`: account-deletion restore-by, data-export download-by, the privacy-flip excerpt, and the "Riwayat edit" version rows. An age would misstate a future deadline, and a history list reads as a log.
- **The timeline-card "Diedit" badge** (STG-12, #338). It needs a timeline wire field and is a separate item.
- **Backend, admin or wire changes.** Admin renders absolute timestamps in its own Pebble templates, and an operator log needs exact times.

## Decisions

### D1 — The ladder: elapsed time first, then the local calendar day
`relativeAge(instantIso, now, zone)` returns a `RelativeAge`, or null when `instantIso` is not a full instant. It works in this order:

1. Elapsed under 60 s, including a negative elapsed from a skewed clock → `JustNow` ("Baru saja").
2. Under 60 min → `Minutes(n)`, floored ("N mnt").
3. Under 24 h → `Hours(n)`, floored ("N j").
4. Otherwise it counts **local calendar days** in `zone` (`localDaysAgo`, clamped to at least 1):
   - 1 → `Yesterday` ("Kemarin");
   - 2 to 6 → `Days(n)` ("N hr");
   - 7 or more → `Date(day, month, year)`, where `year` is null when the instant falls in `now`'s local year. It renders as "11 Jun" or "11 Jun 2025".

Why each rung:
- **"Baru saja" under a minute.** The mockups draw no sub-minute age; their smallest is "2 mnt". The `docs/08` item names a `_just_now` unit, and "0 mnt" would read as a glitch, so the rung uses the common Indonesian "Baru saja".
- **Elapsed before calendar.** A post from 23.50 yesterday, seen at 08.00, reads "8 j", not "Kemarin". That is what "N j" means, and it matches frame 4, where "3 j" sits above "Kemarin".
- **Calendar after 24 h.** "Kemarin" means yesterday's date, not 24 to 48 hours ago. A 30-hour-old post from yesterday morning is "Kemarin", while a 40-hour-old post from two days ago is "2 hr".
- **A date from a week on.** "5 mg" or "3 bln" would add two more unit strings the mockups never show. Past a week, a date is the more useful answer, and it reuses the existing Indonesian `month_short_*` strings, the same set as "Gabung Feb 2026".
- **Floors.** "59 mnt" never rounds up to "1 j" early.

Alternatives considered:
- (B) Pure elapsed buckets: 24 to 48 h → "Kemarin", 48 h+ → "N hr". Rejected, because "Kemarin" would contradict the calendar for posts from the early hours.
- (C) Weeks and months ("N mg", "N bln"). Rejected because the mockups have no such unit (see above).

### D2 — Two forms over one ladder: compact and sentence
`RelativeAgeForm.COMPACT` is the mockup form: "Baru saja", "5 mnt", "2 j", "Kemarin", "3 hr", "11 Jun". It sits on meta lines after a "·" separator or alone (frame 4 `.when`).

`RelativeAgeForm.SENTENCE` is for copy that embeds the time inside a sentence. It renders "baru saja", "5 menit lalu", "2 jam lalu", "kemarin", "3 hari lalu", "11 Jun", so the lines read:
- "Diposting dari Jakarta Selatan, 5 menit lalu";
- "Diposting kemarin";
- "Diedit 2 jam lalu".

The compact form inside these sentences would produce "Diposting dari Jakarta Selatan, 5 mnt" and "Diposting Baru saja", which read as a fragment and a mid-sentence capital.

The date rung is shared by both forms. The sentence form adds 5 strings; the ladder and its tests are shared.
- **Alternative considered:** the compact form everywhere (one string set). Rejected for the copy quality above. Neither docs/03 nor the mockups give a sentence-form example; this decision is declared here for review.

### D3 — Labels re-read the clock once a minute while composed
`relativeAgeLabel(instantIso, clock, form)` holds `now` in a `produceState(clock.now(), clock)` that loops `delay(60_000); value = clock.now()`. A label on screen therefore advances ("5 mnt" → "6 mnt", "59 mnt" → "1 j") without a refresh. A label scrolled off a `LazyColumn` leaves composition, which cancels its loop, so only visible rows tick. Composition itself also re-reads the clock, so a row that scrolls back in is current.
- **Why:** the badge-lit list (STG-45b) and a post-detail screen can stay open for minutes, and a frozen "Baru saja" visibly lies.
- **Pattern:** this mirrors the shipped minute ticks, `DailyCapUpsellDialog`'s and `RateLimitedState`'s `LaunchedEffect { while (…) { delay(60_000) … } }`. It is not a new pattern.
- **Alternatives considered:**
  - (B) One app-wide ticking `CompositionLocal`. That would be a new pattern with no current consumer beyond these labels; one coroutine per visible label is cheap (a phone screen shows about 10).
  - (C) No tick. Labels would refresh only on recomposition. Rejected because a stale "Baru saja" contradicts what the label says.

### D4 — The clock seam stays a `Clock` parameter
`relativeAgeLabel` takes `clock: Clock = Clock.System`, the injectable-`Clock` pattern that `NotificationsScreen`, `ConversationListScreen` and `ChatThreadScreen` already thread.
- `NotificationListItems` passes the screen's injected clock through.
- The card and post-detail call sites use the default `Clock.System`.
- Their screen tests build `created_at` relative to `Clock.System.now()` (for example 18 minutes ago → "18 mnt"). That avoids adding a clock parameter to `PostCard`, `EmbeddedPostCard`, `SearchResultCard` and `PostDetailScreen` purely for tests.
- Boundary determinism lives in the pure `RelativeAgeTest`, with fixed instants and `TimeZone.of("Asia/Jakarta")`.

### D5 — `relativeDayTimeLabel` stays; notifications leave it
After this change the conversation list (frame 2) is the only consumer of `relativeDayTimeLabel`, and it keeps the function: frame 2 draws clock and day labels, and `mobile-chat` specs "the relative `last_message_at`" in that idiom. Its KDoc is narrowed to the conversation row.

The STG-4 design D6 deviation ("Frame 4's relative ages are not adopted") is closed by this change.

### D6 — Which surfaces change: a time-of-post or time-of-event label
The rule is: a label that answers "how long ago did this post, reply, edit or notification happen?" becomes a relative age. A label that is a deadline, a log entry or a chat clock keeps its helper.

Switched:
- `PostIdentityText` (all post cards);
- `PostDetailReplies` row;
- `PostDetailHeader` "Diposting …" and "Diedit …";
- `NotificationListItems` row.

The "Diedit" label already specs "Diedit [relative time]" in `mobile-post-editing`, so this makes the code meet its spec without a spec delta.

### Standards conformance (docs/11)
- **Copy:** CMP Resources only (§2.8 / `mobile-design-system` "User-facing labels are single-language Bahasa Indonesia"). It reuses `date_yesterday` and `month_short_*` and adds 11 strings. There are no format literals in Kotlin; the day/month order lives in `date_day_month` / `date_day_month_year`.
- **State:** no state holder changes. The minute tick is composition-local UI state (§2.4: effects in `LaunchedEffect`/`produceState`, never during recomposition), mirroring `DailyCapUpsellDialog`.
- **Pure-projection testing:** the ladder is Compose-free and covered in commonTest with `kotlin.test`, because Kotest commonTest skips Kotlin/Native. Copy and the tick are covered by Robolectric `runComposeUiTest` with `mainClock.advanceTimeBy(60_000)`, the `DailyCapUpsellDialogTest` precedent.
- **Pattern Registry:** no new pattern and no deviation. No docs/11 amendment is needed.

### Cross-layer scope (docs/12)
This is a **mobile-only** presentation change. The timestamps are already on every wire. Admin has its own absolute-time rendering, which is out of scope by design (an operator log needs exact times, see Non-Goals). The backend is unchanged. No layer is deferred, so no docs/12 §3 deferred requirement is needed.

## Risks / Trade-offs

- **[Risk] Device clock skew** makes fresh items read as future instants. → A negative elapsed renders "Baru saja", never "-3 mnt".
- **[Risk] Robolectric's default time zone differs from WIB**, so the calendar rungs are flaky in screen tests. → Screen tests use only the elapsed rungs (minutes / hours); the calendar rungs are covered in the pure test with an explicit zone. The existing notifications "Kemarin" scenario keeps a 1-day-earlier instant at noon in the host zone, as today.
- **[Risk] A minute boundary during a screen test** (for example "18 mnt" becoming "19 mnt" mid-test). → Fixtures sit mid-minute relative to the test start (18 min 30 s), and a test runs well under 30 s.
- **[Trade-off] One coroutine per visible label.** That is about 10 on a phone screen, each idle in `delay`. This is cheaper than recomposing the whole list from a root ticker.
- **[Trade-off] Sentence-form copy is not in any mockup.** It is declared in D2 for operator review on the PR.

## Migration Plan

Client-only. It ships with the next app build, with no data or wire migration. Rollback is a revert of the PR.

## Open Questions

None blocking. The two forms (D2) are a default to confirm on review.
