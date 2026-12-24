## ADDED Requirements

### Requirement: Post reads carry the public like count

Each wire below SHALL carry the post's public like count on every post as `like_count`: a JSON integer ≥ 0 that is always present, `0` included, and never `null`.

| Wire | Post object |
|---|---|
| `GET /api/v1/timeline/nearby`, `/following`, `/global` | each element of `posts` |
| `GET /api/v1/users/{user_id}/posts` (another user's posts and the caller's own), `GET /api/v1/user/liked-posts` | each element of `posts` |
| `GET /api/v1/posts/{post_id}`, `GET /api/v1/replies/{reply_id}/post` | the body |
| `GET /api/v1/guest/timeline/global` | each element of `posts` |

**Same number as the endpoint.** For one post at one moment, `like_count` on every wire SHALL equal the `count` of `GET /api/v1/posts/{post_id}/likes/count`. Both SHALL read through one shared SQL constant in `infra/supabase`, so the rule exists once:

- a like by a shadow-banned or deleted account does not count, on the reader's own posts and for the reader's own like too;
- the reader's block list SHALL NOT change the number, in either direction, for the reason in § "Count endpoint does NOT apply viewer-block exclusion". So the number is the same for every reader.

**Part of the same query.** The count SHALL be a column of the query that reads the posts, computed on the resolved row, with no further query per post or per page. It SHALL NOT change which posts are returned, their order, the keyset or the page size. A post the reader may not see yields no count.

Search results and the chat's shared-post copy carry no counters and SHALL NOT carry this one.

#### Scenario: Every wire agrees with the endpoint

- **GIVEN** a post liked by three visible users, one shadow-banned user and one deleted user
- **WHEN** a signed-in reader reads it on each signed-in wire that lists it for them, the author reads their own list, a guest reads the guest feed, and the reader calls `GET /api/v1/posts/{post_id}/likes/count`
- **THEN** `like_count` is `3` on every wire AND the endpoint's `count` is `3` AND no post object has a `likeCount` key

#### Scenario: Blocks do not change the number

- **GIVEN** a post by an author with no block to anyone, liked by three visible users, AND a reader who blocked the first liker and was blocked by the second
- **WHEN** that reader and a reader with no blocks read the post on every signed-in wire that lists it for them
- **THEN** `like_count` is `3` for both readers on every wire
- **AND** on the liked list, which needs the reader's own like, each of the two readers gets `4` when they are the fourth liker
- **AND** on the blocking reader's own list, a post liked by the same two users has `like_count = 2`

#### Scenario: A post without likes sends zero

- **WHEN** a post with no `post_likes` rows is read on any wire in the table
- **THEN** its object has the key `like_count` with the value `0`

#### Scenario: The reader's own like counts

- **GIVEN** a post liked by one other visible user
- **WHEN** a visible reader likes it, reads it, takes the like back and reads it again
- **THEN** `like_count` is `2` with `liked_by_viewer = true`, and then `1` with `liked_by_viewer = false`

#### Scenario: A shadow-banned author reads their own post

- **GIVEN** a shadow-banned author whose post is liked by the author and by one visible user
- **WHEN** the author reads the post on Nearby, Global, their own list, their liked list and the single-post read
- **THEN** `like_count` is `1` and `liked_by_viewer` is `true` on each, and the endpoint's `count` is `1`
- **AND** the post is absent from another reader's feeds and from the guest feed, and that reader gets `404` for the single post

#### Scenario: Likes do not multiply rows

- **GIVEN** several posts on one page, each with a different number of likes
- **WHEN** a reader requests the page
- **THEN** each post appears once, with its own number

### Requirement: The app shows the like count on the feed card later

The mobile app SHALL later decode `like_count` on every wire of § "Post reads carry the public like count", draw it next to the like icon on the shared post card, change it together with the like button, and take the post-detail number from the card that opened it. A missing key (an older server) SHALL then mean "no number", never `0`.

This layer is deferred. Blocker category (docs/12 § 3): **(b)**, a dependency. The shared post card is being rebuilt in the change `flat-post-rows` ([#758](https://github.com/aditrioka/nearyou-id/pull/758)), and the number is drawn on the rebuilt card. The operator decided on 2026-12-24 that the server part ships in its own PR. Tracking issue: [#756](https://github.com/aditrioka/nearyou-id/issues/756).

Until then the app SHALL ignore the key, and the card SHALL keep showing no like number (`mobile-post-card` § "Action row renders interactive reply, send and like affordances per mockup frame 1").

#### Scenario: The app reads a response with the new key

- **GIVEN** an app version that does not know `like_count`
- **WHEN** it reads a feed, guest or single-post response that carries the key
- **THEN** every post decodes as before AND the card shows no like number
