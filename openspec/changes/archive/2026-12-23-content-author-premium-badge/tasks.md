## Preflight

**Human-required tasks** (asked through the coordinating session):

- [x] P.1 Answer to the three questions in the PR body (badge rule, guest feed, name colour) before product code. Answered 2026-12-22 by the coordinating session: `premium_active` only, guest feed yes (as its own commit, so it can be taken out), plain name colour
- [x] P.2 A turn on the shared Mac for the Android emulator and the iOS simulator
- [x] P.3 Staging: a branch deploy and smoke before archive (docs/11 § 5 DoD #4), or word that the check after the merge is enough. Answered 2026-12-22 by the coordinating session: no branch deploy, it checks staging after the merge
- [x] P.4 PR #737 merged before the Nearby screen, state and ViewModel are edited (3.3, 3.9)

**Cross-layer cohesion (docs/12)**: backend wires and every mobile surface that shows them ship together. Read paths: design D5. Admin: not applicable. No layer is deferred.

## 1. Backend

- [x] 1.1 `infra/supabase/.../PremiumBadgeSql.kt`: `premiumBadgeSql(alias)` with the alias check, next to `EffectivePrivateSql.kt`
- [x] 1.2 `EXPLAIN (ANALYZE, BUFFERS)` of all ten list and single reads (first and cursor page) on 5,000 users and 200,000 posts, saved BEFORE the queries change. Done instead by removing the badge column from the captured new queries, which gives the queries on `main`
- [x] 1.3 `TimelineRow.authorIsPremium`; Nearby, Following and Global queries project the fragment; `NearbyPostDto` / `FollowingPostDto` / `GlobalPostDto` carry `authorIsPremium` with no default value
- [x] 1.4 `JdbcProfilePostsRepository`: own, author and liked queries project it
- [x] 1.5 `JdbcSinglePostRepository` + `SinglePostRow` + `SinglePostResponse`
- [x] 1.6 `JdbcPostsGuestRepository` + `GuestPostRow` + `GuestPostDto`
- [x] 1.7 `JdbcPostReplyRepository` list (`au`, not `vu`) and insert (a `val` now, annotation kept) statements + `PostReplyRow` + `ReplyDto` (`author_is_premium`)
- [x] 1.8 `JdbcSearchRepository` canonical query + `SearchHit` + `SearchResultDto` (`author_is_premium`)
- [x] 1.9 EXPLAIN again, compared with 1.2; result in the PR body

## 2. Backend tests

- [x] 2.1 `PremiumBadgeSqlTest`: the fragment text and the refused alias
- [x] 2.2 `ContentAuthorPremiumTest` (database): one set of authors (`premium_active`, `free`, expired, `premium_billing_retry`) read through every wire in the `content-author-premium` table. Asserts the value per author, the key's casing, that `false` is sent, that no body has the raw status, and that the profile's `isPremium` agrees
- [x] 2.3 Same file: the viewer's own post on Nearby, Global, own list, liked list and single post, and their own reply in the `201` body and the list; Premium and free, each also shadow-banned
- [x] 2.4 Same file: an author deleted while `premium_active` gives `false` on Nearby, Global, liked list and single post (the other wires do not return a deleted author)
- [x] 2.5 Chat embed: `ChatEmbeddedPostSendTest` already pins the exact snapshot keys; it stays unchanged and green
- [x] 2.6 Existing key-set and serialization tests updated: `TimelinePostKeys.kt`, `SinglePostResponseSerializationTest`, `GuestTimelineRoutesTest`, `GuestTestSupport`

## 3. Mobile

- [x] 3.1 `PostIdentity.kt`: the name line (name + badge) as one small composable; `PostIdentityText(authorIsPremium = false)`; the avatar initials (post card, search card) and the `·` leave the accessibility tree
- [x] 3.2 `PostCardModel.authorIsPremium`; `PostCard` and `SearchResultCard` pass it
- [x] 3.3 Timeline DTOs, display models and `toCardModel()` for Following, Global and Nearby; `NearbyTimelinePost.toTarget()` in `HomeScreen.kt`, and then no default on `PostDetailTarget.authorIsPremium` (Nearby after #737)
- [x] 3.4 Guest DTO and mapping; search DTO, model and fallback target
- [x] 3.5 `PostDetailTarget`, its mappers, `PostTargetResolution`, `SinglePostFullDto`, `PostDetailRoute.authorIsPremium`
- [x] 3.6 Freshness read: `SinglePostDto.authorIsPremium: Boolean? = null`, `PostRefreshOutcome.Loaded`, ViewModel state seeded from the route, `PostHeader` badge
- [x] 3.7 Reply DTO, `ReplyUi`, `ReplyRow` badge (14 dp)
- [x] 3.8 `UserRow`: the name yields to the badge (found while reading the code)
- [x] 3.9 `TimelineChatController.actionFor` + `PostChatTarget` + `toRoute()`; the four hosts pass the flag (Nearby after #737)

## 4. Mobile tests

- [x] 4.1 `PostCardTest`: badge shown right of the name, absent when false, kept at 320 dp and font scale 2 with a 50-character name; the identity header reads name, badge, handle, age
- [x] 4.2 DTO tests for Nearby, Following, Global, guest, search, replies and single post: key true, key false, key missing; the camelCase key does not bind on search
- [x] 4.3 Screen tests for Nearby, Following, Global, the profile tab, guest home and search: only the Premium author's card has the badge
- [x] 4.4 `PostDetailViewModelTest` + `PostDetailScreenTest` (and the two `frame7Deferrals_*` guards, which now guard only the reply like): first paint from the route, the freshness read adds and removes it, a failed or older read keeps it, the long-name header with the follow toggle, reply rows, the viewer's new reply
- [x] 4.5 `NavKeySerializationTest`: round trip with the flag, and a payload without it
- [x] 4.6 Search tap: the flag survives the resolved and the unavailable path; notification target carries it
- [x] 4.7 Card send action: `partnerIsPremium` true and false in the pushed `ChatThreadRoute`; the chat shared-post card has no badge
- [x] 4.8 `UserRow`: a long name keeps the badge visible
- [x] 4.9 iOS flow tests: the badge on a Global card, in the post-detail header and on a reply row
- [x] 4.10 `voiceOverParts` test helper with the iOS five-part rule: every text of the card header, the card, the search card, the post-detail header, a reply name line and the chat shared-post card is reached

## 5. Docs

- [x] 5.1 docs/05: the flag in the Nearby, Following, Global, profile list and search queries, and a note on the shared fragment
- [x] 5.2 docs/02 and docs/03: where the badge shows, and that billing retry shows none; docs/06 § Block User: the guest feed's badge

## 6. Gates and verification

- [x] 6.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest`
- [x] 6.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 6.3 Implementation review, findings applied
- [x] 6.4 Device check against a local backend, with SEBELUM / SESUDAH images that are not committed. Android: every surface, light and dark (guest home in light only), a long name at 200% font size. iOS: post card, post detail, replies and shared-post card, light and dark, and at the largest text size in light. Screen readers: the accessibility tree was read on both, not listened to
- [ ] 6.5 Staging check per P.3 (after the merge, by the coordinating session)
- [x] 6.6 Archive: deltas synced, the new spec has a real Purpose line
