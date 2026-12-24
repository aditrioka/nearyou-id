## MODIFIED Requirements

### Requirement: The wire shape matches the shipped timeline post DTO mixed-case convention

The `SinglePostResponse` serialization MUST match the SHIPPED timeline post DTO casing in `backend/ktor/.../timeline/TimelineRoutes.kt` EXACTLY, which is mixed-case: `cityName` serializes as `@SerialName("city_name")`, `likedByViewer` as `@SerialName("liked_by_viewer")`, `replyCount` as `@SerialName("reply_count")`, and `likeCount` as `@SerialName("like_count")` (snake_case), while `id`, `authorUsername`, `authorDisplayName`, `authorIsPremium`, `content`, `createdAt`, `editedAt`, `isAuthor`, `followedByViewer`, and `distanceM` are bare camelCase. A negative-guard test MUST assert the all-camelCase form does not bind (the PR #128 casing-drift precedent), so the client DTO derived from this contract parses correctly.

#### Scenario: Response serializes with the mixed-case keys

- **WHEN** a `SinglePostResponse` is serialized
- **THEN** the JSON contains the snake_case keys `city_name`, `liked_by_viewer`, `reply_count`, `like_count` AND the bare camelCase keys `id`, `authorUsername`, `authorDisplayName`, `authorIsPremium`, `content`, `createdAt`, `isAuthor`, `followedByViewer` (except for a tombstoned author) (and `editedAt` when the post is edited) AND no snake_case `followed_by_viewer` key

#### Scenario: camelCase cityName does not bind — negative guard

- **GIVEN** a JSON body using the camelCase key `cityName` (instead of the shipped `city_name`)
- **THEN** `SinglePostResponse.cityName` does NOT populate from that key (the `@SerialName("city_name")` mapping is the only binding) — a fixture MUST assert this so the casing regression cannot slip in

### Requirement: GET /api/v1/posts/{post_id} returns a single post's header projection

A Ktor route SHALL be registered at `GET /api/v1/posts/{post_id}` requiring Bearer JWT auth via the `AUTH_PROVIDER_USER` provider. On a successful, viewer-visible read it MUST return `200 OK` with a JSON `SinglePostResponse` body projecting exactly these fields (and no others), so a consumer with no feed card can render a post header AND drive the post-context block action:

- `id` — the post UUID as a String
- `authorUsername` — the author's handle (display identity)
- `authorDisplayName` — the author's display name (display identity)
- `authorIsPremium` — `Boolean`, always present: whether the author shows the Premium badge, per `content-author-premium` § "One rule decides the author Premium flag". It is a display fact the author's profile already shows; it introduces no PII and no coordinate.
- `authorUserId` — `String`, the author's user UUID, exposed at **parity with the timeline post wire** (which already projects `authorUserId`). It MUST NOT be rendered in any UI node; it exists solely to drive the post-context block action (`POST /api/v1/blocks/{authorUserId}` — `mobile-block-from-content`), the same never-rendered, action-only role `post-replies`' `author_id` already plays. This is a deliberate, reviewed relaxation of issue #202's "no author UUID on the single-post wire" stance (see `mobile-block-from-content` design D1): the by-id read joins the timeline wire in carrying the author UUID, while still emitting **no coordinate** (the more sensitive PII).
- `content` — the post text
- `cityName` — the reverse-geocoded city label (the backend empty-string convention `""` is preserved verbatim when unset; never `null`-collapsed differently than the timelines)
- `createdAt` — the creation timestamp as a String
- `editedAt` — `String?`, the timestamp of the post's most recent edit. It MUST be non-null **iff the post has edit history** (one or more `post_edits` rows) and MUST be derived from edit-history existence (e.g. `MAX(post_edits.edited_at)`), NOT from `posts.updated_at` (which is not a reliable edited-signal). For a never-edited post it MUST be `null`/absent (omitted under the app-wide `explicitNulls = false`). This is the only signal the client uses to render the "Diedit" label and to decide whether to surface the edit-history entry; it introduces no PII and no coordinate.
- `isAuthor` — `Boolean`, true iff the calling viewer authored this post. It MUST be computed server-side from `author_id` — a boolean about the *viewer's* relationship to the post. It gates the `mobile-post-editing` Edit affordance AND the `mobile-block-from-content` post-context block affordance (block is shown only when `isAuthor = false`).
- `likedByViewer` — whether the calling viewer has liked this post
- `followedByViewer` — `Boolean`, whether the calling viewer follows the post's author. It MUST be computed from the `follows` primary key (`follower_id = viewer AND followee_id = <resolved post's author_id>`, ≤1 row), on the RESOLVED post only, so a post that does not resolve for the viewer yields no follow signal. It is `false` on the viewer's own post (self-follow is CHECK-impossible). For a tombstoned author (`users.deleted_at` set: the post still surfaces, anonymized as "Akun Dihapus", per `account-deletion-tombstone`) the field MUST be omitted, because the account cannot be followed. It drives the `mobile-post-detail` header follow toggle; it introduces no PII and no coordinate.
- `replyCount` — the post's reply count, computed identically to the timeline DTOs' `reply_count` (NOT viewer-block-filtered — the documented `post-likes` / `post-replies` counter tradeoff)
- `likeCount` — the post's public like count, always present, per `post-likes` § "Post reads carry the public like count": the number `GET /api/v1/posts/{post_id}/likes/count` returns for the same post
- `distanceM` — `Double?`, always `null` in v1 (no viewer-location context on a by-id read)
- `imageUrl` — `String?`, the public delivery URL of an attached image (`image-attached-posts`), `null`/absent for a text-only post

The projection MUST NOT include any `latitude`/`longitude` (raw OR fuzzed) or any other field beyond those listed. `likedByViewer` and `followedByViewer` MUST reflect the calling viewer. `likedByViewer` uses the same PK-scoped `LEFT JOIN post_likes` viewer check the timelines use — `(post_id, user_id)` is the PK, so the join yields ≤1 row.

#### Scenario: Visible post returns the full projection

- **WHEN** an authenticated viewer V calls `GET /api/v1/posts/{P}` for an existing, non-blocked, non-shadow-banned, non-auto-hidden post P authored by another user
- **THEN** the response is `200` with a `SinglePostResponse` body carrying `id = P`, the author's `authorUsername` + `authorDisplayName` + `authorIsPremium`, `authorUserId`, `content`, `cityName`, `createdAt`, `likedByViewer`, `replyCount`, and `likeCount`

#### Scenario: Response carries authorUserId at timeline-wire parity

- **WHEN** an authenticated viewer reads `GET /api/v1/posts/{P}` for a visible post authored by user A
- **THEN** the response `authorUserId` equals A's user UUID (the same value the timeline post wire projects for the same post)

#### Scenario: Edited post carries editedAt

- **GIVEN** post P has one or more `post_edits` rows
- **WHEN** an authenticated viewer reads `GET /api/v1/posts/{P}`
- **THEN** the response `editedAt` is non-null and equals the most recent `post_edits.edited_at` (the `MAX`), enabling the client's "Diedit" label

#### Scenario: Never-edited post omits editedAt

- **GIVEN** post P has no `post_edits` rows
- **WHEN** an authenticated viewer reads `GET /api/v1/posts/{P}`
- **THEN** the response carries no non-null `editedAt` (the field is `null`/absent under `explicitNulls = false`)

#### Scenario: isAuthor reflects the viewer's authorship

- **WHEN** the author of post P reads `GET /api/v1/posts/{P}`
- **THEN** the response `isAuthor` is `true`
- **AND** for any other viewer who can see P, `isAuthor` is `false`

#### Scenario: likedByViewer reflects the viewer's own like state

- **GIVEN** viewer V has liked post P
- **WHEN** V calls `GET /api/v1/posts/{P}`
- **THEN** the response `likedByViewer` is `true`; for a viewer who has not liked P it is `false`

#### Scenario: replyCount reflects the post's reply count

- **GIVEN** post P has 3 replies counted the same way the timelines count `reply_count`
- **WHEN** an authenticated viewer reads `GET /api/v1/posts/{P}`
- **THEN** the response `replyCount` is `3` (not viewer-block-filtered — the documented counter tradeoff)

#### Scenario: Empty city_name is preserved, not crashed

- **WHEN** post P has the empty-string `city_name` convention (`""`)
- **THEN** the response `cityName` is `""` (no crash, no `null` substitution divergence from the timeline wire)

#### Scenario: followedByViewer reflects the viewer's follow of the author

- **GIVEN** viewer V follows user A, and viewer W does not
- **WHEN** V and W each call `GET /api/v1/posts/{P}` for a visible post P authored by A
- **THEN** V's response carries `followedByViewer = true` AND W's carries `followedByViewer = false`

#### Scenario: followedByViewer is false on the viewer's own post

- **WHEN** the author of post P reads `GET /api/v1/posts/{P}`
- **THEN** the response carries `isAuthor = true` AND `followedByViewer = false`

#### Scenario: The reply-parent read carries followedByViewer too

- **GIVEN** viewer V follows user A, and R is a reply V can see on A's post P
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is P's projection with `followedByViewer = true`

#### Scenario: A tombstoned author's post carries no follow state

- **GIVEN** post P by user A, and A's account is tombstoned (`deleted_at` set, `display_name = 'Akun Dihapus'`)
- **WHEN** viewer V calls `GET /api/v1/posts/{P}`
- **THEN** the response is `200` with `authorDisplayName = "Akun Dihapus"` AND no `followedByViewer` key (nor `followed_by_viewer`)

#### Scenario: authorIsPremium follows the author's subscription

- **GIVEN** visible posts by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** an authenticated viewer reads each by id
- **THEN** `authorIsPremium` is `true` for the first and `false` for the other three

#### Scenario: A deleted Premium author's post has authorIsPremium false

- **GIVEN** a post whose author was deleted while `premium_active` and which still surfaces as "Akun Dihapus"
- **WHEN** an authenticated viewer reads it by id
- **THEN** `authorIsPremium` is `false`

#### Scenario: A premium viewer reads their own post

- **GIVEN** a `premium_active` viewer
- **WHEN** they read their own post by id
- **THEN** `authorIsPremium` is `true`

#### Scenario: A reply's parent post carries the same field

- **GIVEN** a visible reply on a `premium_active` author's post
- **WHEN** an authenticated viewer reads `GET /api/v1/replies/{reply_id}/post`
- **THEN** the body has `authorIsPremium = true`
