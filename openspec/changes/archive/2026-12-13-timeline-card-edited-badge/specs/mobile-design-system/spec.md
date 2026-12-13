## MODIFIED Requirements

### Requirement: Post and notification times render as relative ages

Every label that says how long ago a post, a reply, a post edit or a notification happened SHALL render a **relative age**. It SHALL be computed by one shared pure function, `relativeAge(instantIso, now, zone)` in `ui/components/LocalDateLabel.kt`, and rendered by one composable, `relativeAgeLabel(instantIso, clock, form)`. No call site SHALL format an age itself.

**The ladder.** `elapsed = now - instant` is measured first, then local calendar days in the device time zone:

| Condition (first match wins) | Rung | Compact form | Sentence form |
|---|---|---|---|
| `elapsed < 60 s`, including a negative `elapsed` (a future instant from clock skew) | just now | "Baru saja" | "baru saja" |
| `elapsed < 60 min` | `n` = whole minutes, floored | "{n} mnt" | "{n} menit lalu" |
| `elapsed < 24 h` | `n` = whole hours, floored | "{n} j" | "{n} jam lalu" |
| local calendar days ago = 1 (clamped to at least 1) | yesterday | "Kemarin" | "kemarin" |
| local calendar days ago 2–6 | `n` = days | "{n} hr" | "{n} hari lalu" |
| local calendar days ago ≥ 7 | a date | "{d} {Mon}" in `now`'s local year, else "{d} {Mon} {yyyy}" | same as compact |

Copy and formatting rules:
- `{Mon}` is the Indonesian short month (`month_short_*`: Jan … Mei … Agu … Okt … Des).
- A value that is not a full ISO-8601 instant renders its date portion, the `localDateLabel` fallback.
- Every string comes from CMP Resources: `date_yesterday` (reused) plus new `time_ago_*` and `date_day_month*` keys. No unit text or date pattern is a Kotlin literal.

**Forms.**
- The **compact** form is used on meta lines:
  - the post card identity line through the shared `PostIdentityText`, on timeline Nearby / Following / Global, the profile post list, search results and the chat embedded-post card;
  - the post-detail reply row;
  - the Notifikasi row.
- The **sentence** form is used where the time sits inside a sentence: post-detail "Diposting dari {city}, {time}" / "Diposting {time}", the post-detail "Diedit {time}" label, and the same "Diedit {time}" label on the shared post card (timeline Nearby / Following / Global and the profile post lists; `timeline-card-edited-badge`).

**Refresh.** A rendered label SHALL re-read its `Clock` once a minute while it stays in composition, so a visible "5 mnt" becomes "6 mnt" without a reload. Leaving composition stops the tick.

**Not relative ages.** These keep their own helpers:
- the chat time contracts: the conversation-list trail `relativeDayTimeLabel` (frame 2: "09.12" / "Kemarin" / "Sel"), the thread day chips `relativeDayLabel` and the bubble times `localTimeLabel` (frame 5);
- absolute deadlines and history dates via `localDateLabel`: account-deletion restore-by, data-export download-by, the privacy-flip excerpt, and the "Riwayat edit" version rows;
- the profile "Gabung {bulan} {tahun}" join date.

#### Scenario: Under a minute and a future instant read as just now

- **GIVEN** `now = 2026-12-12T05:00:00Z` and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `now`, for `now - 59 s`, and for `now + 3 min`
- **THEN** each returns the just-now rung

#### Scenario: Minute and hour boundaries floor

- **GIVEN** `now = 2026-12-12T05:00:00Z` and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `now - 60 s`, `now - 59 min 59 s`, `now - 60 min`, and `now - 23 h 59 min`
- **THEN** it returns minutes 1, minutes 59, hours 1, and hours 23 respectively

#### Scenario: Elapsed hours win over a crossed midnight

- **GIVEN** `now = 2026-12-12T01:00:00Z` (08.00 WIB) and an instant at `2026-12-11T16:50:00Z` (23.50 WIB the day before)
- **WHEN** `relativeAge` is evaluated in zone `Asia/Jakarta`
- **THEN** it returns hours 8, not yesterday

#### Scenario: Past 24 hours the local calendar day decides

- **GIVEN** `now = 2026-12-12T05:00:00Z` (12.00 WIB) and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `now - 24 h` (12.00 WIB yesterday), `2026-12-11T00:00:00Z` (07.00 WIB yesterday, 29 h ago), `2026-12-10T05:00:00Z` (2 days ago), and `2026-12-06T05:00:00Z` (6 days ago)
- **THEN** it returns yesterday, yesterday, days 2, and days 6 respectively

#### Scenario: Seven days and older read as a date

- **GIVEN** `now = 2026-12-12T05:00:00Z` and zone `Asia/Jakarta`
- **WHEN** `relativeAge` is evaluated for `2026-12-05T05:00:00Z` and for `2025-06-11T05:00:00Z`
- **THEN** it returns the date 5 DECEMBER with no year, and the date 11 JUNE 2025 respectively

#### Scenario: A value that is not a full instant has no relative age

- **WHEN** `relativeAge` is evaluated for `"2026-07-01"` and for `""`
- **THEN** it returns null for both AND `relativeAgeLabel` renders `"2026-07-01"` and `""` respectively

#### Scenario: Each rung renders its compact and sentence copy

- **GIVEN** a fixed clock
- **WHEN** `relativeAgeLabel` renders instants 30 s, 5 min, 2 h, 1 calendar day, 3 calendar days, and 10 days old, in the compact form and then the sentence form
- **THEN** the compact texts are "Baru saja", "5 mnt", "2 j", "Kemarin", "3 hr", and the "{d} {Mon}" date AND the sentence texts are "baru saja", "5 menit lalu", "2 jam lalu", "kemarin", "3 hari lalu", and the same date

#### Scenario: A visible label advances each minute

- **GIVEN** a label rendered from a mutable clock for an instant 1 min 30 s old, showing "1 mnt"
- **WHEN** the clock moves forward one minute and the composition's time advances by 60 s
- **THEN** the same label shows "2 mnt" without being re-rendered by its caller

#### Scenario: Chat keeps its clock and day labels

- **GIVEN** a conversation whose last message was sent today at 09.12 device time
- **WHEN** the conversation list renders
- **THEN** its trailing time is "09.12", not a relative age
