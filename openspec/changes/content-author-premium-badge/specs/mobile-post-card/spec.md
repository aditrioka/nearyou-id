## ADDED Requirements

### Requirement: The card shows the Premium badge next to a Premium author's name

`PostCardModel` SHALL carry `authorIsPremium: Boolean = false`. When it is `true`, the identity header SHALL render the shared `PremiumBadgeIcon` (the `ic_premium_star` glyph in the `primary` tint, `contentDescription` from `profile_premium_badge_icon_description`, "Akun Premium") directly after the display name, 4 dp apart and vertically centred on it. When it is `false` the card SHALL render no badge and look as it did before.

The badge SHALL be drawn by the shared `PostIdentityText`, so the post card and the search result card cannot differ. The chat shared-post card uses the same component and SHALL NOT show the badge: its snapshot has no live subscription state.

A long name SHALL give way to the badge, not the reverse: the display name stays on one line, takes only the width that is left, and ends in an ellipsis. This SHALL hold at large font sizes. The name's colour SHALL stay `onSurface`; the tinted name in mockup frames 1 and 7 belongs to the tenure tiers, which are not shipped.

The badge SHALL NOT be a tap target of its own. Inside the tappable identity header it is read by a screen reader as part of the author: the name, then "Akun Premium".

#### Scenario: A Premium author's card shows the badge

- **WHEN** the card is composed with `authorIsPremium = true` and `authorDisplayName = "Dewi Lestari"`
- **THEN** exactly one node with the content description "Akun Premium" is displayed, to the right of "Dewi Lestari" on the same line

#### Scenario: Other cards show no badge

- **WHEN** the card is composed with `authorIsPremium = false`
- **THEN** no node with the content description "Akun Premium" exists

#### Scenario: A long name keeps the badge visible

- **WHEN** the card is composed at 320 dp width and a font scale of 2 with a 50-character display name and `authorIsPremium = true`
- **THEN** the badge is displayed at its full size inside the card's bounds AND the display name stays on one line

#### Scenario: The chat shared-post card has no badge

- **WHEN** a chat message with a shared post renders
- **THEN** the shared-post card has no node with the content description "Akun Premium"
