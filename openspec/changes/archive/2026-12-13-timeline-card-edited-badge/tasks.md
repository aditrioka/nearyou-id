## Preflight

**Human-required tasks** (routed through the orchestrator session, not the operator directly):

- [x] P.1 Gradle turn for the local gate (`--no-daemon`), granted by the orchestrator.
- [x] P.2 Phone RRGL20CTDBM for the local E2E (slot A: Ktor 8181, PG 54331, Redis 63791). The phone is unlocked by the operator; the agent never enters a PIN.
- [x] P.3 Staging slot: a `deploy-staging.yml --ref timeline-card-edited-badge` branch deploy (runtime-impacting backend change, docs/11 § 5 DoD #4), then the stagingDebug check on the phone. Prefer an already-edited staging post found read-only (Supabase MCP). If none exists, tell the orchestrator which smoke account and post will be edited BEFORE editing.

**Cross-layer cohesion (docs/12)**: backend wire (three timelines + profile lists) and mobile (shared card + three feeds + profile tabs) ship together in this PR. Read paths are enumerated in design D5. Admin: not applicable (no user-feed card; edit history already in `admin-post-edit-history`).

**Test mapping**: every ADDED/MODIFIED scenario maps to a task in § 2 or § 4.

## 1. Backend (design D1–D3)

- [x] 1.1 `infra/supabase/.../PostsTimelineRepository.kt`: `TimelineRow.editedAt: Instant? = null` + the shared `POST_EDITED_AT_SQL` const with KDoc
- [x] 1.2 Nearby / Following / Global repositories: project `$POST_EDITED_AT_SQL AS edited_at` on the outer select; map the column
- [x] 1.3 `JdbcProfilePostsRepository`: own / author / liked queries project the fragment; the shared `toRow()` maps it
- [x] 1.4 `JdbcSinglePostRepository`: replace the private `LEFT JOIN LATERAL … e` with the shared fragment (same value)
- [x] 1.5 `TimelineRoutes.kt`: `editedAt: String? = null` on `NearbyPostDto` / `FollowingPostDto` / `GlobalPostDto`; the Nearby / Following builders and `toGlobalPostDto` map `editedAt?.toString()`
- [x] 1.6 docs/05 § Timeline Implementation: the Nearby / Following / Global / profile canonical queries gain the `edited_at` line + a note on the shared fragment
- [x] 1.7 Review follow-through (docs-only): docs/02 § Post editing + docs/03 say tap-to-open history is post-detail only (a card label is display-only); docs/05 canonical Nearby / Following / Global blocks re-synced to the code (`p.image_id`, Nearby `author_hides_distance`, `JOIN users u`); `mobile-design-system` MODIFIED delta lists the card label as a sentence-form site

## 2. Backend tests

- [x] 2.1 `NearbyTimelineServiceTest`, `FollowingTimelineServiceTest`, `GlobalTimelineServiceTest`: an edited post carries `editedAt` = the latest of two edits, with no `edited_at` key; an unedited post has no `editedAt` key
- [x] 2.2 `ProfilePostsRoutesTest`: author list, own list and liked list carry `editedAt` for edited posts only
- [x] 2.3 New `PostEditedAtIndexTest` (database): EXPLAIN of the fragment alone, `enable_seqscan = off`, rolled back; a `post_edits` index named, no `Seq Scan on post_edits`
- [x] 2.4 `JdbcSinglePostRepositoryTest` / `SinglePostRoutesTest` stay green on the shared fragment

## 3. Mobile (design D6, D7)

- [x] 3.1 Client DTOs: `editedAt: String? = null` on the Nearby / Following / Global `*PostDto`
- [x] 3.2 `NearbyTimelinePost` / `FollowingTimelinePost` / `GlobalTimelinePost` carry `editedAt`; `toUi()` and the three `toCardModel()` mappers pass it
- [x] 3.3 `PostCard.kt`: `PostCardModel.editedAt: String? = null`, `POST_CARD_EDITED_LABEL_TAG`, and the label per design D6 (reuses `post_edit_edited_label`, no new string)
- [x] 3.4 `mobile-ui-foundation` checklist pass on the card (tokens, strings, a11y, light + dark). Light was verified on device. Dark uses the same `colorScheme.primary` token as the post-detail label and was not device-verified

## 4. Mobile tests

- [x] 4.1 `PostCardTest`: label shown with "Diedit 5 menit lalu" for an edited model; absent for `editedAt = null`; tapping it fires `onOpen` once and no other callback
- [x] 4.2 DTO decode tests (Nearby / Following / Global): `editedAt` present → decoded; absent → `null`
- [x] 4.3 Screen tests on all three feeds: an edited post's card shows the label and an unedited post's card does not
- [x] 4.4 Profile post tabs: an edited post in the Postingan tab shows the label, an unedited one does not

## 5. Gates + verification

- [x] 5.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest` green (orchestrator Gradle turn, `--no-daemon`)
- [x] 5.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` green locally
- [x] 5.3 Local E2E on the phone (dev flavor → local Ktor :8181): SEBELUM/SESUDAH evidence on Global, Nearby and Following, never committed
- [x] 5.4 Staging check (stagingDebug → api-staging, branch deploy): an edited post shows "Diedit" on a feed card
- [x] 5.5 Review: one general sub-agent lens (no migration, no security-invariant change); findings applied in the PR body
- [x] 5.6 Archive: sync the deltas; update the `mobile-post-editing` Purpose line (the timeline-card badge is no longer follow-up work)
