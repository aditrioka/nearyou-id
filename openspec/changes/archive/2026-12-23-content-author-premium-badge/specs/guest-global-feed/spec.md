## MODIFIED Requirements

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
| `editedAt` | ISO-8601; omitted when never edited |

The response MUST NOT contain the author's user id, latitude, longitude, any distance, any like state, or any sign that the post has a photo. Every post has text, so a post with a photo is served as its text. The names and casing of shared keys SHALL match the signed-in `GlobalPostDto`.

The response body SHALL be `{ "posts": [...] }`, plus `"upsell": { "hard": true }` only at the hourly cap.

#### Scenario: Exact key set

- **WHEN** a guest reads a feed that holds a text-only, never-edited post
- **THEN** that post object has exactly the keys `id`, `authorUsername`, `authorDisplayName`, `authorIsPremium`, `content`, `city_name`, `createdAt`, `reply_count`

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
