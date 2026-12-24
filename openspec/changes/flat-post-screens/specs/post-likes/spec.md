## RENAMED Requirements

- FROM: `### Requirement: The app shows the like count on the feed card later`
- TO: `### Requirement: The app shows the like count of every post it lists`

## MODIFIED Requirements

### Requirement: The app shows the like count of every post it lists

The mobile app SHALL decode `like_count` on every wire of § "Post reads carry the public like count" that it uses: the Nearby, Following, Global and guest feeds, the profile lists, and the single-post read. It SHALL draw the number next to the like icon of the shared post card (`mobile-post-card`) and hand it to post detail when a card is opened (`mobile-post-detail`).

The field SHALL be optional in the app. A missing key (an older server) SHALL mean "not known", so no number is shown. It SHALL NOT be read as `0`.

The number SHALL follow the like button at once: one more when the post becomes liked, one less when it stops being liked, and never below zero. It SHALL change only when the like state of the shown post really changes. When the request fails, the number SHALL return together with the like state. A number that is not known SHALL stay not known.

The number is public and the like state is the reader's own. For a shadow-banned reader they can differ by their own like; this is accepted (§ "Post reads carry the public like count").

#### Scenario: Every post read decodes the count

- **GIVEN** a Nearby, Following, Global, guest, profile and single-post response, each with a post that carries `"like_count": 12`
- **WHEN** the app reads them
- **THEN** each post has the like count 12 AND a post with `"like_count": 0` has 0

#### Scenario: A missing key is not zero

- **GIVEN** a response from an older server without `like_count`
- **WHEN** the app reads it
- **THEN** every post decodes, with the like count not known AND liking such a post shows no number

#### Scenario: The number follows the like button

- **GIVEN** a feed with a post that has 12 likes and is not liked by the viewer
- **WHEN** the viewer taps like and the server confirms it, and then taps again
- **THEN** the card shows 13 before the server answers and still 13 after it AND then 12

#### Scenario: A failed like brings the number back

- **GIVEN** a feed with a post that has 12 likes and is not liked
- **WHEN** the viewer taps like and the request ends in a rate limit, a gone post or a network error
- **THEN** the post is not liked and shows 12 again

#### Scenario: A refresh during the like does not count twice

- **GIVEN** a like in flight on a post that showed 12
- **WHEN** a refresh brings the post back as liked with 13, and then the like is confirmed
- **THEN** the card shows 13
