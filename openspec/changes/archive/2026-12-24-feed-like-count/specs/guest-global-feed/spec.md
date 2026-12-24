## MODIFIED Requirements

### Requirement: Guest feed never shows more than a signed-in stranger sees

The feed query SHALL read `FROM visible_posts` joined to `visible_users` on the author, and SHALL exclude every author whose profile is effectively private per the canonical `effectivePrivateSql` fragment, including the 72-hour grace window. It MUST NOT read raw `posts` or raw `users`, and MUST NOT read `actual_location`.

There is no viewer, so the query SHALL NOT read `user_blocks`, and SHALL read `post_likes` only to count a post's likes. The SQL-holding declaration SHALL carry `@AllowMissingBlockJoin` with that reason. `BlockExclusionJoinRule` itself MUST NOT be changed.

The reply count SHALL use the same expression as the signed-in feed: replies by shadow-banned or deleted repliers and deleted replies do not count. The like count SHALL be the signed-in one too (`post-likes` § "Post reads carry the public like count").

#### Scenario: Shadow-banned author

- **GIVEN** a post by an author with `is_shadow_banned = TRUE`
- **WHEN** a guest reads the feed
- **THEN** the post is absent

#### Scenario: Auto-hidden or deleted post

- **GIVEN** one post with `is_auto_hidden = TRUE` and one with `deleted_at` set
- **WHEN** a guest reads the feed
- **THEN** both are absent

#### Scenario: Premium author with a private profile

- **GIVEN** an author with `private_profile_opt_in = TRUE` whose `subscription_status` is `premium_active` or `premium_billing_retry`
- **WHEN** a guest reads the feed
- **THEN** the author's posts are absent

#### Scenario: Lapsed author inside the 72-hour flip window

- **GIVEN** an author whose Premium has ended and whose `privacy_flip_scheduled_at` is in the future
- **WHEN** a guest reads the feed
- **THEN** the author's posts are absent

#### Scenario: Lapsed author after the flip window

- **GIVEN** an author whose Premium has ended and whose `privacy_flip_scheduled_at` is in the past or null
- **WHEN** a guest reads the feed
- **THEN** the author's posts are present

#### Scenario: Opt-in without Premium does not hide

- **GIVEN** a Free author with `private_profile_opt_in = TRUE` and no scheduled flip
- **WHEN** a guest reads the feed
- **THEN** the author's posts are present

#### Scenario: Deleted account

- **GIVEN** a post whose author has `users.deleted_at` set
- **WHEN** a guest reads the feed
- **THEN** the post is absent

#### Scenario: Reply count skips hidden repliers

- **GIVEN** a post with one visible reply, one reply by a shadow-banned user, and one deleted reply
- **WHEN** a guest reads the feed
- **THEN** its `reply_count` is 1

#### Scenario: Like count skips hidden likers

- **GIVEN** a post liked by one visible user, one shadow-banned user and one deleted user
- **WHEN** a guest reads the feed
- **THEN** its `like_count` is 1

### Requirement: Guest post wire shape carries no author id or coordinates

Each post SHALL be serialized from a dedicated guest DTO with exactly these keys:

| Key | Value |
|---|---|
| `id` | Post UUID |
| `authorUsername`, `authorDisplayName` | Author identity as shown on the card |
| `authorIsPremium` | Boolean, always present: whether the author shows the Premium badge, per `content-author-premium` § "One rule decides the author Premium flag" |
| `content` | Post text |
| `city_name` | City name, `""` when unknown |
| `createdAt` | ISO-8601 |
| `reply_count` | Integer |
| `like_count` | Integer, always present: the public like count, per `post-likes` § "Post reads carry the public like count" |
| `editedAt` | ISO-8601; omitted when never edited |

The response MUST NOT contain the author's user id, latitude, longitude, any distance, any person's like state, or any sign that the post has a photo. Every post has text, so a post with a photo is served as its text. The names and casing of shared keys SHALL match the signed-in `GlobalPostDto`.

The response body SHALL be `{ "posts": [...] }`, plus `"upsell": { "hard": true }` only at the hourly cap.

#### Scenario: Exact key set

- **WHEN** a guest reads a feed that holds a text-only, never-edited post
- **THEN** that post object has exactly the keys `id`, `authorUsername`, `authorDisplayName`, `authorIsPremium`, `content`, `city_name`, `createdAt`, `reply_count`, `like_count`

#### Scenario: Optional keys appear when set

- **GIVEN** an edited post
- **WHEN** a guest reads the feed
- **THEN** the post also has `editedAt`

#### Scenario: A photo is never sent

- **GIVEN** a post with a photo
- **WHEN** a guest reads the feed
- **THEN** the post is listed AND the raw response body holds neither an `imageUrl` key nor the image id

#### Scenario: No identifiers in the raw body

- **WHEN** a guest reads a feed that holds posts with known authors and coordinates
- **THEN** the raw response body contains none of the author UUIDs AND none of the keys `authorUserId`, `latitude`, `longitude`, `distanceM`, `liked_by_viewer`

#### Scenario: Guests see the same flag as signed-in readers

- **GIVEN** posts on the feed by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** a guest reads the feed
- **THEN** `authorIsPremium` is `true` on the first author's post and `false` on the other three
