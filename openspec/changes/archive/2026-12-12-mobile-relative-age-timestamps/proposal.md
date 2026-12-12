## Why

The mockups show post and notification times as relative ages: "5 mnt" on the feed cards (frame 1), "· 25 mnt" on reply rows (frame 7), and "5 mnt" / "1 j" / "Kemarin" / "2 hr" on Notifikasi (frame 4). The app instead renders a device-local ISO date on every post card ("2026-05-31"). The Notifikasi rows use the conversation-list day/time idiom ("07.43", "Kemarin", "Sel"). Several specs list relative formatting as deferred: `mobile-post-card`, `mobile-post-detail` and `mobile-search`, through the `mobile-timeline-relative-timestamp` follow-up in `docs/08` § Phase 3. `mobile-post-editing` already promises a "Diedit [relative time]" label but renders a date.

The operator split this out of STG-4 on 2026-12-11 (`mobile-notifications-grouping-and-freshness` design D6) as STG-46, part of the feature-complete-on-staging push.

## What Changes

- **One shared relative-age formatter** in `ui/components/LocalDateLabel.kt`:
  - a pure, Compose-free `relativeAge(instantIso, now, zone)` ladder;
  - a `@Composable relativeAgeLabel(instantIso, clock, form)` that maps it to Bahasa Indonesia strings through CMP Resources and advances once a minute while the label is on screen.
- **The ladder** works on the elapsed time and the local calendar day:
  - under 1 minute (a future instant from clock skew included) → "Baru saja";
  - under 1 hour → "N mnt";
  - under 24 hours → "N j";
  - then the local calendar day: the day before → "Kemarin", 2 to 6 days → "N hr";
  - 7 or more days → a short date, "11 Jun" in the current year and "11 Jun 2025" otherwise.
- **Two forms over one ladder:**
  - The **compact** form, the mockup's "· 5 mnt", goes on meta lines.
  - The **sentence** form ("5 menit lalu", "kemarin", …) goes inside the copy that embeds a time: "Diposting dari {city}, {time}" and "Diedit {time}".
- **Call sites switched to relative ages (timestamps only):**
  - every post card's identity line, through the shared `PostIdentityText`: timeline Nearby / Following / Global, the profile post list, search results, and the chat embedded-post card;
  - post-detail reply rows;
  - the post-detail "Diposting dari …" line and its "Diedit …" label;
  - Notifikasi rows.
- **Unchanged, with their own contracts:**
  - The chat surfaces keep their clock / day labels: conversation-list `relativeDayTimeLabel` (frame 2: "09.12" / "Kemarin" / "Sel"), the thread's day chips and bubble times (frame 5). `relativeDayTimeLabel` therefore stays.
  - Absolute deadlines keep `localDateLabel`: settings restore-by / download-by, the privacy-flip excerpt, and the "Riwayat edit" version dates.
  - "Gabung {bulan} {tahun}" stays as it is.
- **Not in scope:** the "Diedit" badge on timeline cards (STG-12, #338) is untouched.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `mobile-design-system`: ADDED "Post and notification times render as relative ages". It defines the ladder, the two forms, the per-minute refresh, the CMP-Resources-only copy, the surfaces that use it, and the surfaces that keep their own time contracts.
- `mobile-post-card`: MODIFIED "Card layout renders identity header, content, and location meta per mockup frames 1 and 19". The time label becomes the compact relative age, and the deferral note is removed.
- `mobile-post-detail`: MODIFIED "PostDetailScreen renders the post-detail surface". The (a) "Diposting dari …" line uses the sentence-form relative age, and the deferral note is removed.
- `mobile-search`: MODIFIED "The search result card renders only API display fields and no PII". The result card's time is the compact relative age, and the deferral note is removed.
- `mobile-notifications-list`: MODIFIED "A notification row renders a per-type icon container, an unread tint and dot, and a day/time label". The row's label is the compact relative age instead of `relativeDayTimeLabel`.

## Impact

- **Mobile only.**
  - Code: `:mobile:app` commonMain + tests.
  - Strings: `:shared:resources`, 11 new strings.
  - No backend, admin, wire, migration or dependency change.
- Files:
  - `ui/components/{LocalDateLabel,PostIdentity}.kt`;
  - `screens/post/{PostDetailHeader,PostDetailReplies}.kt`;
  - `screens/notifications/NotificationListItems.kt`;
  - KDoc in `PostCard.kt`, `SearchResultCard.kt`, `EmbeddedPostCard.kt` and `ConversationListScreen.kt`.
- Tests:
  - new `RelativeAgeTest` (commonTest, the boundary ladder) and `RelativeAgeLabelTest` (Robolectric: copy and minute tick);
  - updated `PostCardTest`, `PostDetailScreenTest`, `EmbeddedPostCardTest`, `NotificationsScreenTest`.
- Docs:
  - `docs/03-UX-Design.md` gains the relative-time ladder;
  - the `docs/08` § Phase 3 "Relative timestamps" item is marked shipped.
