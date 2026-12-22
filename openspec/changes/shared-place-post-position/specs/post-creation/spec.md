## MODIFIED Requirements

### Requirement: Single-INSERT transactional write

The endpoint SHALL determine `display_location` in the app layer (`coordinate-jitter`: a known place keeps its shown position, a new place gets a new shift) and INSERT the `posts` row in a single statement that populates both `actual_location` and `display_location`. It MUST NOT INSERT with a NULL `display_location` and later UPDATE.

#### Scenario: Both geographies populated on the inserted row
- **WHEN** a successful POST completes and the author has no shown position within 750 m
- **THEN** the inserted row's `actual_location` and `display_location` are both non-null AND the great-circle distance between them is between 50 and 500 meters inclusive

#### Scenario: Distance at a known place
- **WHEN** a successful POST completes and the author already has a shown position within 750 m
- **THEN** the inserted row's `actual_location` and `display_location` are both non-null AND the distance between them (`ST_Distance` on `geography`, as the lookup measures it) is at most 750 meters

### Requirement: post_id is UUIDv7 generated in the app layer

The `id` column value for a new `posts` row SHALL be a UUIDv7 generated in the Kotlin app layer before the INSERT, so the HMAC input for the `display_location` of a new place is known before the row exists.

#### Scenario: UUIDv7 format
- **WHEN** a successful POST completes
- **THEN** the response's `id` is a UUID whose version nibble is `7`
