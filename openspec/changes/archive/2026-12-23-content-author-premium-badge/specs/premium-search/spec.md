## ADDED Requirements

### Requirement: Search results carry the author Premium flag

Every element of the `GET /api/v1/search` response's `results` SHALL carry the snake_case boolean `author_is_premium`, always present, per `content-author-premium` § "One rule decides the author Premium flag". The canonical FTS query SHALL project it from the `visible_users u` row it already joins. The match clause, the auto-hide filter, the block exclusion, the private-profile gate, the ordering and the paging SHALL be unchanged.

#### Scenario: Results carry each author's flag

- **GIVEN** posts that match a query by a `premium_active` author, a `free` author, an author whose subscription expired and a `premium_billing_retry` author
- **WHEN** a Premium viewer searches for it
- **THEN** `author_is_premium` is `true` on the first author's result and `false` on the other three
