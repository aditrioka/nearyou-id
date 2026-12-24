## Why

The approved redesign shows the number of likes on every post card. Today no post read carries that number. The app can only ask for it one post at a time with `GET /api/v1/posts/{post_id}/likes/count`, which would mean 30 extra requests per feed page. The operator decided on 2026-12-24 that the number shows in the feed and that the server part ships in its own PR. This change is that server part.

## What Changes

- **New field.** Every wire that returns a post card or a post header carries `like_count`, a whole number that is always sent, `0` included:
  - Nearby, Following and Global;
  - the profile lists (another user's posts, the caller's own posts, the caller's liked posts);
  - the single post, and the parent post of a reply, which has the same shape;
  - the guest feed.
- **Same number as the existing endpoint.** The field equals what `GET /api/v1/posts/{post_id}/likes/count` returns: likes by shadow-banned and deleted accounts do not count, and the reader's block list deliberately does not matter. The counting SQL is now declared once and used by both, so the two cannot drift apart.
- **One query per page.** The count is a column of the query each read already runs.
- **Guests see the number.** The guest feed's closed key list and its "no `post_likes`" rule change on purpose. The guest still gets no like state of anybody.

**Not in this change:**
- The app. It ignores the new key until its own change draws the number (deferred requirement in `post-likes`, issue [#756](https://github.com/aditrioka/nearyou-id/issues/756)).
- Search results and the chat's shared-post copy. Neither carries counters today (design D4).
- `GET /likes/count` stays as it is. The installed app uses it.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `post-likes`: two ADDED requirements. One says which post reads carry the public like count and that it equals the endpoint's. The other defers the app's part.
- `nearby-timeline`, `following-timeline`, `global-timeline`: MODIFIED response shape. The closed key set includes `like_count`.
- `profile-post-lists`: MODIFIED. The post shape and the counter rule include `like_count`.
- `single-post-read`: MODIFIED. The exact field list and the casing rule include `like_count`.
- `guest-global-feed`: MODIFIED. The exact key set includes `like_count`, and the query may read `post_likes` for the count only.

## Impact

- **Backend**
  - `infra/supabase`: one shared SQL fragment; the queries in `JdbcPostsTimelineRepository`, `JdbcPostsFollowingRepository`, `JdbcPostsGlobalRepository`, `JdbcProfilePostsRepository`, `JdbcSinglePostRepository`, `JdbcPostsGuestRepository`; `JdbcPostLikeRepository.countVisibleLikes` reads through the same fragment. Rows: `TimelineRow`, `SinglePostRow`, `GuestPostRow`.
  - `backend/ktor`: `NearbyPostDto`, `FollowingPostDto`, `GlobalPostDto`, `SinglePostResponse`, `GuestPostDto` and their mappers.
- **Docs**: docs/05 canonical queries, docs/06 the "Like counter" row of the known shadow-ban leaks.
- **Wire compatibility**: additive. The app's JSON reader ignores keys it does not know, so installed versions keep working.
- **Hot paths**: one more index-served count per listed post. EXPLAIN before and after goes in the PR body (design D3).
- **No** migration, new index, new route, new dependency or new string key.
- **Not changed**: `mobile/**`, admin.
