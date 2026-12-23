# content-author-premium Specification

## Purpose
`content-author-premium` decides when the author of a post or a reply shows the Premium badge next to their name. It holds the one rule for that flag, the shared SQL fragment every content query uses for it, and the list of wires that carry it, so an author has the same badge on their content as on their profile, in follow lists and in chat. The flag is for display only: it never grants or refuses a feature. How each screen draws the badge is in the screen's own capability (`mobile-post-card`, `mobile-post-detail`, `mobile-search`).

## Requirements
### Requirement: One rule decides the author Premium flag

A content author's **Premium display flag** SHALL be `true` if and only if the author's `users.subscription_status` is `premium_active` AND the account is not deleted (`users.deleted_at IS NULL`). `free` and `premium_billing_retry` SHALL both give `false`. This is the badge rule `user-profile-read` uses for `isPremium`, so an author who shows a badge on a post also shows it on their profile, and the reverse. It is a display fact only. It SHALL NOT be used to grant or refuse any feature: entitlement checks keep their own rule, where `premium_billing_retry` still counts as Premium.

The rule SHALL be declared once, as the SQL fragment `premiumBadgeSql(alias)` in `infra/supabase`, and every query that returns a content author SHALL project it from the same row that supplies the author's display name. On the wires where a shadow-banned caller still sees their own content that row is raw `users`, never `visible_users`: reading it from the view would switch the caller's own badge off and tell them they are banned. The projection SHALL NOT add a join, a subquery, a predicate or a sort key, and SHALL NOT change which rows a query returns. The fragment SHALL refuse an alias that is not a plain SQL identifier.

#### Scenario: An active subscriber has the flag

- **GIVEN** an author with `subscription_status = 'premium_active'` and `deleted_at IS NULL`
- **WHEN** any content read returns one of their posts or replies
- **THEN** the author Premium flag is `true`

#### Scenario: Free, expired and billing-retry authors do not

- **GIVEN** an author who was never Premium, an author whose subscription expired (`subscription_status` is back to `free`), and an author in billing retry (`premium_billing_retry`)
- **WHEN** a content read returns their posts
- **THEN** the flag is `false` for all three

#### Scenario: A deleted author never has the flag

- **GIVEN** a deleted author whose row still says `subscription_status = 'premium_active'` AND whose post stays visible as "Akun Dihapus"
- **WHEN** a content read returns that post
- **THEN** the flag is `false`

#### Scenario: A shadow-banned Premium caller sees no difference on their own content

- **GIVEN** a shadow-banned `premium_active` caller with a post they liked and a reply
- **WHEN** the caller reads it on Nearby, Global, their own post list, their liked list, the single-post read and the reply list, and posts another reply
- **THEN** the flag is `true` in every response, as it is for a `premium_active` caller who is not banned

#### Scenario: Content and profile agree

- **GIVEN** one author each in `premium_active`, `premium_billing_retry` and `free`, none of them deleted
- **WHEN** a viewer reads a post by each and the profile of each
- **THEN** the post's flag equals the profile's `isPremium` for every author

#### Scenario: The fragment refuses anything but an alias

- **WHEN** `premiumBadgeSql` is called with `"u; DROP TABLE users"`
- **THEN** it throws `IllegalArgumentException`

### Requirement: Every wire that returns a content author carries the flag

Each wire below SHALL carry the flag on every element, as a JSON boolean that is always present, `false` included. The key follows the casing of that wire's other author fields:

| Wire | Key |
|---|---|
| `GET /api/v1/timeline/nearby`, `/following`, `/global` | `authorIsPremium` |
| `GET /api/v1/users/{user_id}/posts`, `GET /api/v1/user/liked-posts` | `authorIsPremium` |
| `GET /api/v1/posts/{post_id}`, `GET /api/v1/replies/{reply_id}/post` | `authorIsPremium` |
| `GET /api/v1/guest/timeline/global` | `authorIsPremium` |
| `GET /api/v1/posts/{post_id}/replies`, and the `201` body of `POST` on the same path | `author_is_premium` |
| `GET /api/v1/search` | `author_is_premium` |

The chat embed snapshot SHALL NOT carry the flag: it is a frozen copy from the moment of sharing, and a subscription is a live state. No wire SHALL carry the raw `subscription_status`.

#### Scenario: The flag is sent when false

- **GIVEN** a free author's post that is visible on each wire in the table
- **WHEN** a client reads each wire
- **THEN** each element holds the wire's key with the JSON value `false` (the key is not omitted)

#### Scenario: The raw subscription status is never sent

- **GIVEN** posts and replies by authors in `premium_active` and `premium_billing_retry`
- **WHEN** a client reads each wire in the table
- **THEN** no response body contains `subscription_status`, `premium_active` or `premium_billing_retry`

#### Scenario: A shared post in chat carries no flag

- **WHEN** a Premium author's post is shared into a conversation
- **THEN** the stored and returned embed snapshot has no author Premium key

