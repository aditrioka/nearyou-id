## ADDED Requirements

### Requirement: Guest feed cards show the Premium badge

The guest feed's client DTO SHALL decode the bare camelCase `authorIsPremium` key as `Boolean = false`, and the guest home SHALL pass it to the shared post card, which shows or omits the badge per `mobile-post-card`. The badge SHALL NOT be a tap target and SHALL NOT open the login wall on its own.

#### Scenario: A guest sees the badge on a Premium author's card

- **GIVEN** a guest feed read that returns one post with `"authorIsPremium": true` and one without the key
- **WHEN** the guest home renders them
- **THEN** exactly one card shows the badge, the first post's
