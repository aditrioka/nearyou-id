## ADDED Requirements

### Requirement: The card shows the Premium badge next to a Premium author's name

`PostCardModel` SHALL carry `authorIsPremium: Boolean = false`. When it is `true`, the identity header SHALL render the shared `PremiumBadgeIcon` (the `ic_premium_star` glyph in the `primary` tint, `contentDescription` from `profile_premium_badge_icon_description`, "Akun Premium") directly after the display name, 4 dp apart and vertically centred on it. When it is `false` the card SHALL render no badge and look as it did before.

The badge SHALL be drawn by the shared `PostIdentityText`, so the post card and the search result card cannot differ. The chat shared-post card uses the same component and SHALL NOT show the badge: its snapshot has no live subscription state.

A long name SHALL give way to the badge, not the reverse: the display name stays on one line, takes only the width that is left, and ends in an ellipsis. This SHALL hold at large font sizes. The name's colour SHALL stay `onSurface`; the tinted name in mockup frames 1 and 7 belongs to the tenure tiers, which are not shipped.

The badge SHALL NOT be a tap target of its own. Inside the tappable identity header it is read by a screen reader as part of the author: the name, then "Akun Premium", then the handle and the age.

On iOS, VoiceOver gets at most the first five text parts of one tappable element; Compose drops the rest. TalkBack has no such limit. The avatar's initials and the `·` separators are decorative, so on the post card and the search result card they SHALL be left out of the accessibility tree. Without this the badge would push the age off a Premium author's card and the text off a search result, and the location row's separator would push out the "Diedit" label. No text of the card SHALL come after the fifth part of its tappable element. The same holds for the chat shared-post card: there the name, the handle and the age SHALL be one spoken part.

#### Scenario: A Premium author's card shows the badge

- **WHEN** the card is composed with `authorIsPremium = true` and `authorDisplayName = "Dewi Lestari"`
- **THEN** exactly one node with the content description "Akun Premium" is displayed, to the right of "Dewi Lestari" on the same line

#### Scenario: Other cards show no badge

- **WHEN** the card is composed with `authorIsPremium = false`
- **THEN** no node with the content description "Akun Premium" exists

#### Scenario: A long name keeps the badge visible

- **WHEN** the card is composed at 320 dp width and a font scale of 2 with a 50-character display name and `authorIsPremium = true`
- **THEN** the badge is displayed at its full size inside the card's bounds AND the display name stays on one line

#### Scenario: The badge does not cost the spoken age

- **WHEN** the card is composed with `authorIsPremium = true`
- **THEN** the identity header's accessibility text is, in order, the display name, the badge's "Akun Premium", the handle and the age, with neither the avatar's initials nor the separator

#### Scenario: VoiceOver reaches the last text of a full card

- **WHEN** the card is composed with an image, a city, a distance and an edit
- **THEN** the card's accessibility text has five parts, in order: the content, the image's description, the city, the distance and the "Diedit" label

#### Scenario: VoiceOver reaches the last text of a shared-post card

- **WHEN** a shared-post card with a city renders and the post was edited since it was shared
- **THEN** its accessibility text has five parts, in order: the "Postingan dibagikan" label, the author (name, handle and age), the content, the city and the "Diedit sejak dibagikan" banner

#### Scenario: The chat shared-post card has no badge

- **WHEN** a chat message with a shared post renders
- **THEN** the shared-post card has no node with the content description "Akun Premium"

## MODIFIED Requirements

### Requirement: Card renders no author UUID and no raw coordinates

The rendered card tree SHALL NOT contain the author's `author_user_id` UUID nor any raw `latitude`/`longitude` value — only the display identity (`authorDisplayName`, the Premium badge, the @-handle), `city_name`, and the `DistanceRenderer` string represent author/location. The component SHALL NOT log post fields.

#### Scenario: UUID and coordinates absent from the rendered tree

- **GIVEN** a post authored by `author_user_id = "11111111-1111-1111-1111-111111111111"` at `latitude = -6.21`, `longitude = 106.85` with `authorUsername = "raka.jkt"`
- **WHEN** the card is rendered
- **THEN** the tree contains NO node whose text contains "11111111-1111-1111-1111-111111111111", "-6.21", or "106.85" AND contains the "@raka.jkt" handle node
