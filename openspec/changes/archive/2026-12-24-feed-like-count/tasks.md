## Preflight

**Human-required tasks**: none. No credential, console setting, migration or device is needed.

**Cross-layer cohesion (docs/12)**: backend only. Read paths: design D4. Mobile is deferred as an explicit requirement in `post-likes`, blocker category (b), tracked by [#756](https://github.com/aditrioka/nearyou-id/issues/756). Admin: not applicable.

## 1. Backend

- [x] 1.1 `EXPLAIN (ANALYZE, BUFFERS)` of the eight queries without the new column (first page and cursor page), on 5,000 users and 200,000 posts
- [x] 1.2 `VISIBLE_LIKE_COUNT_SQL` next to `POST_EDITED_AT_SQL`; `countVisibleLikes` reads through it and keeps the block-exclusion comment at its call site
- [x] 1.3 `TimelineRow.likeCount` (no default); Nearby, Following, Global and the three profile queries project it; `NearbyPostDto`, `FollowingPostDto`, `GlobalPostDto` carry `like_count` with no default value
- [x] 1.4 `SinglePostRow` + `SinglePostResponse`
- [x] 1.5 `GuestPostRow` + `GuestPostDto`
- [x] 1.6 EXPLAIN again, compared with 1.1; result in the PR body

## 2. Backend tests

- [x] 2.1 `PostLikeCountTest` (database), over HTTP on every wire of the `post-likes` table: visible, shadow-banned and deleted likers; the number equals `GET /likes/count`; no camelCase key
- [x] 2.2 Same file: blocks in both directions between reader and liker change nothing, and two readers get the same number
- [x] 2.3 Same file: zero likes sends `0`; the reader's own like counts, and leaves the number when it is taken back
- [x] 2.4 Same file: a shadow-banned author reads their own post, own like not counted, `liked_by_viewer` still `true`; other readers and guests do not get the post
- [x] 2.5 Same file: a page of posts with many likes returns each post once, with its own number
- [x] 2.6 Existing key-set and serialization tests updated: `TimelinePostKeys.kt`, `SinglePostResponseSerializationTest`, `GuestTimelineRoutesTest`, `GuestTestSupport`

## 3. Docs

- [x] 3.1 docs/05: the count in the Nearby, Following, Global and profile queries, a note on the shared constant, the guest and self-arm paragraphs; docs/06: the like-counter and follow-count rows of the known leaks (neither client cache they named exists), and the counts in the guest limit

## 4. Gates and verification

- [x] 4.1 `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`
- [x] 4.2 The installed app's reader: the shipped mobile DTOs decode a feed, guest and single-post body that has `like_count` (throwaway check, nothing under `mobile/**` is committed)
- [x] 4.3 Local server on its own Postgres and Redis: every wire read once with `curl`, compared with `GET /likes/count`
- [x] 4.4 Implementation review, findings applied
- [x] 4.5 Archive: deltas synced
- [ ] 4.6 Staging check after the merge, by the coordinating session
