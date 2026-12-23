## Why

A Premium author's badge shows on their profile, in follow lists, in search suggestions, in the new-message picker and in chat, but not next to their name on the posts and replies they write. That is where other people see them most. The mockup board shows the badge there (`dev/mockups/nearyou-screens-mockup.html`, frames 1, 2, 3, 7 and the guest home), and `mobile-post-detail` carries an explicit deferral for the reply row, tracked by issue [#575](https://github.com/aditrioka/nearyou-id/issues/575).

The blocker was a product question (may others see the badge on content?) and missing data (no content wire carries an author-premium flag). The operator answered the question on 2026-12-22: yes, on posts and replies. This change adds the flag and draws the badge, server to app.

## What Changes

- **One rule, one fragment.** The flag is true when the author's `subscription_status` is `premium_active` and the account is not deleted. This is the display rule the profile, follow lists, chat and search suggestions already use. It is declared once as an SQL fragment, `premiumBadgeSql(alias)`, next to `effectivePrivateSql`, and every content query uses it.
  - A billing-retry author (`premium_billing_retry`) keeps Premium access but shows no badge, as on their own profile today. See design D1.
  - A deleted author's posts stay visible as "Akun Dihapus", and the row can still say `premium_active`. The flag is false for them. See design D2.
- **Backend wires.** Every wire that returns a content author gains a Boolean that is always present:
  - `authorIsPremium` on Nearby, Following, Global, the profile post lists, the single-post read (and the reply-parent read, which has the same shape), and the guest feed.
  - `author_is_premium` on the reply list, the reply `201` body and search results, whose wires are snake_case.
- **Mobile.** The shared `PremiumBadgeIcon` ("Akun Premium") shows after the author's name on the post card (Nearby, Following, Global, profile tabs, guest home), the search result card, the post-detail header and each reply row. A long name is cut with an ellipsis and the badge stays visible.
- **Post detail** gets the flag from the card that opened it, so the badge is there on the first paint, and refreshes it with the existing freshness read.
- **Card to chat.** Opening a chat from a card now passes the flag, so the thread header shows the partner's badge at once. Until now it passed `false` because the timeline wire had no flag.
- **Found while reading the code**: in `UserRow` (follow lists, search suggestions, new-message picker) a long name pushes the badge out of the row. Fixed in the same PR, reported under "Also fixed".
- **Screen readers.** On iOS, VoiceOver gets at most five text parts of one tappable card, and today's card already has five. The decorative initials and separator leave the accessibility tree, so the badge does not push out the age. Search result cards now also get their text read; until now it was the sixth part. See design D7.

**A declared difference from the mockup.** Frames 1 and 7 also tint the author's name. In the board that tint is the tenure-tier colour with its shine animation (`pname-sapphire`, `pname-gold`). Both are out of scope for this change, and the profile and chat list show a plain name beside the badge today. So the name stays plain here too. See design D7.

**Not in this change:** tenure tiers, the shine animation, payments, any admin surface.

## Capabilities

### New Capabilities

- `content-author-premium`: the one rule for the author-premium display flag, its shared SQL fragment, and the list of wires that carry it.

### Modified Capabilities

- `nearby-timeline`, `following-timeline`, `global-timeline`: one ADDED requirement each, the flag on that wire; MODIFIED response shape, whose closed key set now includes `authorIsPremium`.
- `profile-post-lists`, `post-replies`, `premium-search`: one ADDED requirement each, the flag on that wire.
- `single-post-read`: MODIFIED. The exact field list and the casing rule include `authorIsPremium`.
- `guest-global-feed`: MODIFIED. The exact key set includes `authorIsPremium`.
- `mobile-post-card`: one ADDED requirement, the badge on the shared identity text; MODIFIED "Card renders no author UUID and no raw coordinates".
- `mobile-nearby-timeline`, `mobile-following-timeline`, `mobile-global-timeline`: one ADDED requirement each, the decoded flag reaches the card; MODIFIED "render only" list of display fields.
- `mobile-profile-post-tabs`, `mobile-guest-browse`: one ADDED requirement each, the decoded flag reaches the card.
- `mobile-search`: MODIFIED "The search result card renders only API display fields and no PII" (the badge joins the display identity), plus one ADDED requirement for the decoded flag and the tap target.
- `mobile-post-detail`: MODIFIED `PostDetailRoute` field list, header source (the freshness read also refreshes the flag) and "render only" list; MODIFIED deferral requirement (the badge item is removed, per-reply likes stay deferred); ADDED requirements for the header badge and the reply badge.
- `mobile-chat-embedded-posts`: MODIFIED. A card's send action passes the author's flag to the thread header.
- `mobile-paywall`: MODIFIED. One sentence that said only the profile badge ships.

## Impact

- **Backend**
  - `infra/supabase/.../PremiumBadgeSql.kt` (new, one function).
  - Queries: `JdbcPostsTimelineRepository`, `JdbcPostsFollowingRepository`, `JdbcPostsGlobalRepository`, `JdbcProfilePostsRepository`, `JdbcPostsGuestRepository`, `JdbcSinglePostRepository`, `JdbcPostReplyRepository`, `JdbcSearchRepository`. Each already joins the author's `users` row, so the flag adds a column, not a join.
  - Rows and DTOs: `TimelineRow`, `GuestPostRow`, `SinglePostRow`, `PostReplyRow`, `SearchHit`; `NearbyPostDto`, `FollowingPostDto`, `GlobalPostDto`, `GuestPostDto`, `SinglePostResponse`, `ReplyDto`, `SearchResultDto`.
- **Mobile**: the matching client DTOs and display models, `PostIdentityText`, `PostCard`, `SearchResultCard`, `PostHeader`, `ReplyRow`, `PostDetailRoute` and its mappers, `TimelineChatController`, `UserRow`.
- **Docs**: docs/05 canonical queries (Nearby, Following, Global, profile lists, search) and a note on the shared fragment; docs/02 and docs/03 say where the badge shows. No canonical rule changes.
- **Wire compatibility**: additive. An older app ignores the key. A new app on an older backend decodes a missing key as `false` and shows no badge.
- **Hot paths**: the queries keep their joins, predicates, order and limits. EXPLAIN before and after goes in the PR body (design D3).
- **No** migration, new index, new route, new dependency or new string key.
- **Not changed**: chat embed snapshots (design D5), notifications (no badge there today), admin.
