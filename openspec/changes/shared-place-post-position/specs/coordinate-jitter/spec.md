## ADDED Requirements

### Requirement: Posts by one author from one place share a shown position

A place is the position that the create request carries. When a post is created, the system SHALL look for the oldest stored post (`created_at`, then `id`) of the same author whose `display_location` is at most 750 m from the position of the new post.

- **Known place.** If there is one, the new post SHALL store exactly the same `display_location`.
- **New place.** If there is none, `display_location` SHALL be calculated by `JitterEngine.offsetByBearing` from the position and the id of the new post.
- **Which rows count.** Every stored post of the author SHALL count, soft-deleted and auto-hidden posts included. Posts of other authors SHALL NOT count.
- **What is read.** The lookup SHALL use `display_location` only. It MUST NOT read `actual_location`.
- **Order.** The lookup SHALL run after the moderator's `Verdict.Reject` short-circuit and before the per-area density gate. The gate SHALL use the position that the post stores.
- **Failure.** If the lookup fails or takes longer than 5 seconds, no post SHALL be created. Neither the response nor the error log SHALL contain the position.
- **Two posts at the same moment.** Both MAY be treated as a new place. Later posts from there then use the older of the two.

A post's `display_location` SHALL NOT change after the post is created, by later posts or by an edit.

#### Scenario: Same place, same shown position
- **GIVEN** an author has no posts
- **WHEN** the author creates three posts at one position
- **THEN** the three rows store the same `display_location`

#### Scenario: A short distance away
- **GIVEN** an author has no posts
- **WHEN** the author creates a post and then another one 240 m away
- **THEN** both rows store the same `display_location`

#### Scenario: Another place
- **GIVEN** an author has no posts
- **WHEN** the author creates a post and then another one 1,300 m away
- **THEN** the second row stores a different `display_location`, 50 to 500 meters from its own position

#### Scenario: Posting while moving
- **GIVEN** an author has no posts
- **WHEN** the author creates twelve posts in a line, each 300 m from the one before
- **THEN** every row's `display_location` is at most 750 meters from its `actual_location`

#### Scenario: The oldest is used, not the nearest
- **GIVEN** an author has an older post whose `display_location` is 600 m from a position and a newer one whose `display_location` is 100 m from it
- **WHEN** the author creates a post at that position
- **THEN** the new row stores the `display_location` of the older post

#### Scenario: Only the shown position is compared
- **GIVEN** an author has a post whose `display_location` is 100 m from a position and whose `actual_location` is 2 km from it, and another author has a post the other way round
- **WHEN** each of the two creates a post at that position
- **THEN** the first author's new row stores the `display_location` of the earlier post AND the second author's new row stores a new one

#### Scenario: A deleted or hidden post still counts
- **GIVEN** an author's only post at a place is soft-deleted or auto-hidden
- **WHEN** the author creates a post at the same position
- **THEN** the new row stores the `display_location` of that post

#### Scenario: Another author has another shown position
- **WHEN** two authors each create a post at the same position
- **THEN** the two rows store different `display_location` values

#### Scenario: The density gate counts the stored position
- **WHEN** an author creates a post at a known place
- **THEN** the per-area density gate counts it in the cell of the `display_location` that the post stores

#### Scenario: A failed lookup creates no post
- **WHEN** the lookup fails or reaches its time limit
- **THEN** no `posts` row is created AND the per-area density gate has not counted a post AND neither the response nor the error log contains the position
