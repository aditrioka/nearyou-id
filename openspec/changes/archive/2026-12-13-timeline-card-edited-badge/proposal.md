## Why

`mobile-post-editing` (PR #326) shipped the "Diedit [relative time]" label on the **post-detail** surface only. Its spec carries an explicit deferral requirement, "This change does not add a timeline-card edited indicator", tracked by issue [#338](https://github.com/aditrioka/nearyou-id/issues/338). As a result, a reader scrolling Nearby, Following or Global cannot tell that a post was changed after it was published. That edited state is the whole point of the transparency label (docs/02 § Post editing: "Diedit [relative time]").

The blocker was data: the timeline queries and DTOs carry no edited signal, and `posts` has no edited column. The only source is the append-only `post_edits` history (V22), which `single-post-read` already reads as `MAX(post_edits.edited_at)`.

## What Changes

- **Backend wire (Nearby, Following, Global, and the profile post lists)**: every timeline post element gains an optional bare-camelCase `editedAt` (ISO-8601 string). It is the post's most recent `post_edits.edited_at`, and it is absent (`explicitNulls = false`) for a never-edited post.
  - The value comes from ONE shared scalar subquery, `(SELECT MAX(pe.edited_at) FROM post_edits pe WHERE pe.post_id = p.id)`, applied to the already-resolved page rows. It is a one-row probe on the existing `post_edits_post_id_idx (post_id, edited_at DESC)`, at most one per page row.
  - `single-post-read` switches to the same shared fragment (same value, one definition), so the card and the detail can never disagree about whether a post is edited.
  - No migration, no new index, no new route. Visibility, block exclusion, the self arm, `display_location` and the keyset are unchanged.
- **Profile post lists** (`GET /api/v1/users/{id}/posts`, `GET /api/v1/user/liked-posts`): they reuse the `GlobalPostDto` element and render through the same shared card. docs/12 § 2.3 requires every read path that returns the entity to carry the field, so these lists carry `editedAt` too.
- **Mobile card (`mobile-post-card`)**: `PostCardModel` gains `editedAt: String?`. When it is non-null, the shared `PostCard` renders "Diedit {relative time}" below the location meta row and above the action row. The label reuses post detail's `post_edit_edited_label` string and its `RelativeAgeForm.SENTENCE` age, in the same style (`bodySmall`, `primary`). It is not a separate tap target: tapping the card opens post detail, where the label opens "Riwayat edit". Absent `editedAt` → no label, so the card is unchanged.
- **Mobile feeds**: the Nearby, Following and Global client DTOs and their display models carry `editedAt` through to the card model. The profile post tabs reuse the Global model, so they get it with no extra mapping.
- **`mobile-post-editing`**: the deferral requirement is renamed and modified. It now says timeline cards surface the edited state through the shared post card.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `nearby-timeline`, `following-timeline`, `global-timeline`: one ADDED requirement each. The response projects `editedAt` from the shared edited-at subquery, index-served, and the canonical query otherwise stays unchanged.
- `profile-post-lists`: one ADDED requirement, the same `editedAt` projection on both list reads.
- `mobile-post-card`: one ADDED requirement, the "Diedit" label on the shared card.
- `mobile-nearby-timeline`, `mobile-following-timeline`, `mobile-global-timeline`: one ADDED requirement each. The DTO decodes `editedAt` and the card shows or omits the label.
- `mobile-profile-post-tabs`: one ADDED requirement, the profile list cards show the label through the shared Global model.
- `mobile-post-editing`: RENAMED + MODIFIED. "This change does not add a timeline-card edited indicator" becomes "Timeline cards surface the edited state through the shared post card".
- `mobile-design-system`: MODIFIED. "Post and notification times render as relative ages" lists the card's "Diedit {time}" label among the sentence-form sites.

## Impact

- **Backend**:
  - `infra/supabase/.../PostsTimelineRepository.kt`: `TimelineRow.editedAt` and the shared `POST_EDITED_AT_SQL` fragment.
  - Repositories: `JdbcPostsTimelineRepository.kt`, `JdbcPostsFollowingRepository.kt`, `JdbcPostsGlobalRepository.kt`, `JdbcProfilePostsRepository.kt`, and `JdbcSinglePostRepository.kt`, which drops its private LATERAL for the shared fragment.
  - `backend/ktor/.../timeline/TimelineRoutes.kt`: `editedAt` on `NearbyPostDto` / `FollowingPostDto` / `GlobalPostDto` and their mappers.
  - Tests:
    - The three timeline service tests and `ProfilePostsRoutesTest`: edited → present, unedited → absent.
    - A new EXPLAIN test that plans the shared fragment alone and asserts it is served by a `post_edits` index.
    - The existing `JdbcSinglePostRepositoryTest` / `SinglePostRoutesTest` stay green.
- **Mobile**:
  - Client DTOs: `timeline/{Nearby,Following,Global}TimelineApiClient.kt`.
  - Display models and mappers: `screens/timeline/{Nearby,Following,Global}TimelineUiState.kt` and the three `toCardModel()` mappers.
  - The card: `ui/components/PostCard.kt` (`PostCardModel.editedAt` + the label).
  - Tests: `PostCardTest`, the three timeline screen tests, the profile posts screen test, and DTO decode tests.
- **Docs**: docs/05 § Timeline Implementation. The Nearby / Following / Global / profile canonical queries gain the `edited_at` projection line. docs/05 also gets two found-while fixes to the same canonical blocks: the projected columns missing there are added (`p.image_id`, plus Nearby's `author_hides_distance`), and `JOIN visible_users u` becomes `JOIN users u` to match the code. **Docs amended**: docs/02 § Post editing and docs/03 now say the tap-to-open "Riwayat edit" behaviour is post-detail only; on a card the label is display-only (design D6).
- **Strings**: none new. `post_edit_edited_label` ("Diedit %1$s") is reused.
- **Admin**: not applicable. Admin already has the per-post edit history viewer (`admin-post-edit-history`), and no admin surface renders the user feed card (docs/12 § 2).
- **Search**: `premium-search` results are a reduced snippet projection with no city, image, like or reply state. They render through `SearchResultCard`, not the shared post card, and are out of scope (design D5).
- **Wire compatibility**: an additive optional field. Older app builds ignore it (`ignoreUnknownKeys = true`). A new app on an older backend decodes it as `null` and shows no label. Backend + mobile ship in this one PR.
- No Flyway migration, no new route, no new dependency, no new string key.
