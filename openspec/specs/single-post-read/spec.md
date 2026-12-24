# single-post-read Specification

## Purpose

The single-post-read capability provides `GET /api/v1/posts/{post_id}` (Bearer JWT via `AUTH_PROVIDER_USER`) — the by-id single-post projection that lets a consumer with no feed card (notably notification deep-links into a post/reply) render a post header. It returns the display fields of a post header (the exact list is in the requirements below), plus `authorUserId` at timeline-wire parity (never rendered). Like the timelines, it carries no coordinates. Reads are shadow-ban-safe, bidirectional-block-aware, and auto-hide-safe via the shipped `resolveVisiblePost` two-arm gate (`visible_posts` with bidirectional `user_blocks` exclusion, `UNION ALL` an own-content raw-`posts` self arm so a shadow-banned author still reads their own post), collapsing every unresolvable cause — unknown, soft-deleted, shadow-banned author, auto-hidden, blocked-in-either-direction — to one constant, direction-less `404 post_not_found`. It is read-only and adds no schema.
## Requirements
### Requirement: Other-viewer reads resolve through visible_posts and collapse hidden posts to 404

For a read where the post's author is NOT the calling viewer, the post MUST be resolved through the `visible_posts` view (never a raw `FROM posts` business read outside the sanctioned own-content arm). A post that is soft-deleted (`posts.deleted_at IS NOT NULL`), whose author is shadow-banned (`is_shadow_banned = TRUE`), or that is content-moderation auto-hidden (`is_auto_hidden = TRUE`) MUST be unresolvable for other viewers and MUST produce `404 post_not_found`. An unknown post UUID MUST also produce `404 post_not_found`.

As of `account-deletion-tombstone` (V28), a post whose author is **tombstoned** (account hard-deleted: `users.deleted_at IS NOT NULL`, NOT shadow-banned) MUST instead resolve to `200` with the author identity **anonymized** (`authorDisplayName = "Akun Dihapus"`, `authorUsername` of the `deleted_user_…` form — the placeholder is set server-side on the tombstoned row). This is because `visible_posts` now surfaces tombstoned authors' non-soft-deleted, non-auto-hidden posts (per the `visible-posts-view` capability); the author's account deletion no longer hides their post (the previous "author … soft-deleted … MUST produce 404" clause is removed for the tombstone case). Soft-deleted POSTS, shadow-banned authors, and auto-hidden posts still collapse to `404`.

#### Scenario: Unknown post UUID
- **WHEN** an authenticated viewer calls `GET /api/v1/posts/<uuid that does not exist>`
- **THEN** the response is `404` with body `{"error":{"code":"post_not_found"}}`

#### Scenario: Soft-deleted post
- **WHEN** an authenticated viewer (not the author) calls `GET /api/v1/posts/{P}` where P has `deleted_at` set
- **THEN** the response is `404 post_not_found`

#### Scenario: Shadow-banned author hides the post from other viewers
- **WHEN** an authenticated viewer V calls `GET /api/v1/posts/{P}` where P's author (≠ V) is shadow-banned
- **THEN** the response is `404 post_not_found` (P is absent from `visible_posts`)

#### Scenario: Auto-hidden post
- **WHEN** an authenticated viewer (not the author) calls `GET /api/v1/posts/{P}` where P has `is_auto_hidden = TRUE`
- **THEN** the response is `404 post_not_found`

#### Scenario: Tombstoned author's post resolves to 200, anonymized
- **WHEN** an authenticated viewer V (≠ author) calls `GET /api/v1/posts/{P}` where P's author is hard-deleted (`users.deleted_at` set, `is_shadow_banned = FALSE`) and P is non-soft-deleted, non-auto-hidden, and not bidirectionally blocked
- **THEN** the response is `200` with `authorDisplayName = "Akun Dihapus"` and `authorUsername` matching `deleted_user_…` — the post is no longer hidden by the author's deletion

### Requirement: A shadow-banned author reads their own post via the own-content arm

The resolution MUST include an own-content self arm — a raw `posts` read scoped to `id = :postId AND author_id = :viewerId AND deleted_at IS NULL`, `UNION ALL`-ed with the `visible_posts` arm (mirroring the shipped `resolveVisiblePost` shape, allowlisted via `@AllowRawPostsRead`) — so that a shadow-banned or auto-hidden author can still read their OWN post. The author's own soft-deleted post MUST still produce `404`. Overlap between the two arms for a normal author's visible post MUST be harmless (`LIMIT 1` over identical ids).

#### Scenario: Shadow-banned author reads their own live post

- **WHEN** a shadow-banned author A calls `GET /api/v1/posts/{P}` for their own non-deleted post P
- **THEN** the response is `200` with the full projection (the own-content arm resolves P even though the `visible_posts` arm excludes A's shadow-banned content)

#### Scenario: Author's own soft-deleted post still 404s

- **WHEN** author A calls `GET /api/v1/posts/{P}` for their own post P where P has `deleted_at` set
- **THEN** the response is `404 post_not_found` (the own-content arm requires `deleted_at IS NULL`)

### Requirement: The single-post read is bidirectional-block-aware and leak-safe

The read MUST be filtered against `user_blocks` in BOTH directions on the `visible_posts` arm: if the calling viewer has blocked the post's author, OR the author has blocked the viewer, the endpoint MUST return `404 post_not_found` with a CONSTANT, byte-identical body and NO direction hint — indistinguishable from the unknown-post, soft-deleted, shadow-banned, and auto-hidden responses. The block predicate MUST be expressed as bidirectional `user_blocks` NOT-IN subqueries (the `blocker_id` / `blocked_id` token pair). Because the read goes through `visible_posts` (which does not trip `BlockExclusionJoinRule`), the linter does not enforce this and the both-direction scenarios below are the guardrail. The constant `404` body MUST be emitted via `respondText` (not the negotiated `respond`) so it stays byte-identical regardless of serializer settings, AND it MUST be byte-identical to the shipped `LikeRoutes` / `ReplyRoutes` `POST_NOT_FOUND_BODY` constant — the established cross-route `post_not_found` contract (the same byte-equality guard `user-profile-read` shares with `FollowRoutes`).

#### Scenario: Viewer has blocked the author

- **WHEN** an authenticated viewer V who has blocked author A calls `GET /api/v1/posts/{P}` where P is authored by A
- **THEN** the response is `404` with body `{"error":{"code":"post_not_found"}}` (no indication a block exists or its direction)

#### Scenario: Author has blocked the viewer

- **WHEN** an authenticated viewer V calls `GET /api/v1/posts/{P}` where P's author A has blocked V
- **THEN** the response is `404` with body `{"error":{"code":"post_not_found"}}`, byte-identical to the viewer-blocked-author, unknown-post, and soft-deleted responses

#### Scenario: All 404 causes are byte-identical

- **WHEN** comparing the `404` response bodies for the unknown-post, soft-deleted, shadow-banned-author, auto-hidden, viewer-blocked-author, and author-blocked-viewer cases
- **THEN** every body is byte-identical to `{"error":{"code":"post_not_found"}}` (one opaque code; no cause or direction leaks)

#### Scenario: The 404 body is byte-identical to the shipped like/reply post_not_found body

- **WHEN** comparing this endpoint's `404` body to the `POST_NOT_FOUND_BODY` constant emitted by the shipped `LikeRoutes` / `ReplyRoutes` (`{"error":{"code":"post_not_found"}}`)
- **THEN** the bytes are identical (the cross-route `post_not_found` contract; mirrors the `user-profile-read` ↔ `FollowRoutes` byte-equality guard) — a fixture MUST assert this so a future divergent literal cannot slip in

### Requirement: The single-post read rejects malformed and unauthenticated requests

A non-UUID `{post_id}` path segment MUST produce `400` with an `invalid_request` error code (distinct from the `404 post_not_found` resource result). A caller without a valid Bearer JWT MUST be rejected at the auth boundary with `401` before any resolution runs.

#### Scenario: Malformed (non-UUID) post id

- **WHEN** an authenticated viewer calls `GET /api/v1/posts/not-a-uuid`
- **THEN** the response is `400` with an `invalid_request` error code (NOT `404`)

#### Scenario: Unauthenticated request

- **WHEN** a caller without a valid Bearer JWT calls `GET /api/v1/posts/{any-uuid}`
- **THEN** the response is `401` and no post resolution is performed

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

### Requirement: The single-post projection carries no raw coordinates and exposes authorUserId at timeline-wire parity

The `SinglePostResponse` MUST NOT declare or emit any `latitude` or `longitude` (raw OR fuzzed), faithful to issue #202's coordinate discipline and the `PostDetailRoute` no-coordinates rule. It MAY — and as of `mobile-block-from-content` DOES — declare and emit `authorUserId` (the author's user UUID), at parity with the timeline post wire which already projects it: the value is never rendered in any UI node and exists only to drive the post-context block action. Any geographic derivation that ever enters this path MUST come from `display_location` (HMAC-fuzzed), never `actual_location`; in v1 no coordinate is emitted at all.

#### Scenario: Response body contains authorUserId but no coordinates

- **WHEN** an authenticated viewer reads `GET /api/v1/posts/{P}` for a visible post
- **THEN** the response JSON carries an `authorUserId` key (the author UUID, at timeline-wire parity) AND has no `latitude` / `longitude` key (raw or fuzzed)

#### Scenario: distanceM is never a non-null value in v1

- **WHEN** an authenticated viewer reads `GET /api/v1/posts/{P}` for a visible post
- **THEN** the response carries no non-null `distanceM` (the field is `null`/absent — a by-id read has no viewer-location context)

### Requirement: GET /api/v1/replies/{reply_id}/post resolves a visible reply to its parent post

The backend SHALL expose `GET /api/v1/replies/{reply_id}/post` (Bearer JWT via `AUTH_PROVIDER_USER`). It returns the parent post of a reply the caller can see, in the SAME `SinglePostResponse` projection, mixed-case wire, and field set as `GET /api/v1/posts/{post_id}`. It is used by notification deep-links whose target is a reply (`post_auto_hidden` with `target_type = "reply"`).

Resolution SHALL run in two steps.

**Step 1, the reply gate.** Resolve the reply's `post_id` through ONE SQL literal over `post_replies` that applies the canonical reply-list visibility predicates, keyed on the reply id:
- `deleted_at IS NULL`.
- Shadow-ban exclusion on the reply author via `LEFT JOIN visible_users` with the `(vu.id IS NOT NULL OR pr.author_id = :viewer)` own-reply bypass.
- `(is_auto_hidden = FALSE OR pr.author_id = :viewer)`: the auto-hide own-reply bypass.
- Bidirectional `user_blocks` NOT-IN on the reply author: both the `blocker_id =` and the `blocked_id =` subqueries in the same literal (`BlockExclusionJoinRule`).

**Step 2, the parent read.** Read the resolved `post_id` through the UNCHANGED single-post resolution (`PostReadService.getById`). The parent therefore inherits every single-post-read invariant: `visible_posts` with the bidirectional block NOT-IN on the post author, the own-content self arm, and NO coordinate or `display_location` projection.

Response mapping:
- An unknown reply, a reply hidden from the caller at step 1, and a parent unresolvable at step 2 SHALL all produce the SAME constant body `404 {"error":{"code":"post_not_found"}}`. It is emitted byte-identically via `respondText`, so a caller cannot tell which entity is hidden or which direction a block runs.
- A non-UUID `reply_id` SHALL produce `400 invalid_request`.
- A missing or invalid token SHALL produce `401`.

The endpoint is read-only, adds no schema, and SHALL NOT be rate-limited at the per-endpoint layer (parity with `GET /api/v1/posts/{post_id}`).

#### Scenario: A visible reply resolves to its parent post

- **GIVEN** viewer V, post P by author A (visible to V), and a live reply R on P by author B (visible to V)
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is `200` with the `SinglePostResponse` for P (`id = P`, P's content and author display identity, the mixed-case `city_name`/`liked_by_viewer`/`reply_count` keys) AND no `latitude`/`longitude`/`display_location`/`actual_location` key is present

#### Scenario: The author of an auto-hidden reply resolves its parent

- **GIVEN** reply R on visible post P, where R has `is_auto_hidden = TRUE` and was authored by V
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is `200` with P (the auto-hide own-reply bypass)

#### Scenario: Another viewer cannot resolve an auto-hidden reply

- **GIVEN** reply R by B with `is_auto_hidden = TRUE`
- **WHEN** viewer V (≠ B) calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is `404` with body exactly `{"error":{"code":"post_not_found"}}`

#### Scenario: A soft-deleted reply is unresolvable

- **GIVEN** reply R with `deleted_at` set (including the caller's own)
- **WHEN** any viewer calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is the constant `404 post_not_found`

#### Scenario: A shadow-banned reply author is hidden from others but not from themself

- **GIVEN** reply R by B, where B is shadow-banned, on a post visible to everyone
- **WHEN** viewer V (≠ B) calls `GET /api/v1/replies/{R}/post` AND B calls the same route
- **THEN** V receives the constant `404 post_not_found` AND B receives `200` with the parent post

#### Scenario: A block in either direction with the reply author hides the reply

- **GIVEN** reply R by B on a post visible to V, and a `user_blocks` row V→B (or B→V)
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is the constant `404 post_not_found` for both directions (byte-identical bodies)

#### Scenario: An unresolvable parent collapses to the same 404

- **GIVEN** a visible reply R whose parent post P is soft-deleted, OR auto-hidden (V not P's author), OR authored by a shadow-banned user (V not that user), OR authored by a user in a block relationship with V in either direction
- **WHEN** V calls `GET /api/v1/replies/{R}/post`
- **THEN** the response is the constant `404 post_not_found`, byte-identical to the unknown-reply case

#### Scenario: Unknown reply, malformed id, and unauthenticated calls

- **WHEN** V calls the route with a UUID matching no reply, OR a non-UUID `reply_id`, OR no Authorization header
- **THEN** the responses are respectively the constant `404 post_not_found`, `400` with `error.code = "invalid_request"`, and `401`

