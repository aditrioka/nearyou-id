# mobile-post-card Specification

## Purpose

`mobile-post-card` is the ONE shared timeline post-card contract for `:mobile:app` — the `ui/components/` composable (docs/11 § 2.1 reuse-first) that the Nearby, Following, Global and guest feeds and the profile lists consume, ending the per-screen card duplication the 2026-06-10 audit flagged (item 05-#11: `NearbyPostCard` / `GlobalPostCard` / `PostHeader` near-verbatim copies that drifted). It pins the look and behavior to the canonical mockup (`dev/mockups/nearyou-screens-mockup.html`, per docs/11 § 2.8): a flat row over the full width with a thin line below, a deterministic letter avatar on `NearYouTheme` tonal containers, one identity line (display name, @handle and age), content, an optional photo, the coral location-pin meta row with the shared `DistanceRenderer`, and the action row with reply, like and direct message at equal distances (`mobile-inline-post-actions`). A count shows only when there is something to count, and the like count only when the caller has one. It also carries the card-level safety rules: the author UUID and raw coordinates are structurally absent from the rendered model, and the whole row opens the detail while the author, the overflow menu and the action row are the only other tap targets (no dead controls: an action without a handler is absent).
## Requirements
### Requirement: One shared post-card composable lives in ui/components and is the only timeline card implementation

The mobile app SHALL ship a single shared post-card composable (file: `mobile/app/src/commonMain/kotlin/id/nearyou/app/ui/components/PostCard.kt`) — the first occupant of the docs/11 § 2.1 target-shape `ui/components/` package (design-system composables shared by ≥2 screens). `NearbyTimelineScreen` and `GlobalTimelineScreen` SHALL render their feed items EXCLUSIVELY through this composable; the per-screen `NearbyPostCard` / `GlobalPostCard` duplicates SHALL be deleted (absorbing the post-card half of audit item 05-#11 — the list-state kit half is explicitly NOT part of this capability). Future feed/profile/search surfaces SHALL consume this composable (MODIFY-by-consuming, the `mobile-design-system` pattern) rather than re-deriving a card. The composable SHALL be built entirely from `NearYouTheme` tokens (no color/typography literals) and SHALL render correctly under both light and dark schemes. No hardcoded UI string literals SHALL appear in the component source (Compose Multiplatform Resources only).

#### Scenario: Nearby and Global render through the shared card and the local copies are gone

- **WHEN** inspecting `screens/timeline/NearbyTimelineScreen.kt`, `screens/timeline/GlobalTimelineScreen.kt`, and `ui/components/PostCard.kt`
- **THEN** both screens render feed items via the `ui/components` post-card composable AND neither screen file declares its own card composable (`NearbyPostCard` / `GlobalPostCard` no longer exist)

#### Scenario: Card renders under both schemes from theme tokens

- **WHEN** the card is composed under `NearYouTheme` light and under `NearYouTheme` dark with the same post
- **THEN** it renders without crash in both AND the component source contains no hex color literals (theme tokens only)

### Requirement: Card layout renders identity header, content, and location meta per mockup frames 1 and 19

The card SHALL be a **flat row** per the canonical mockup (frames 1 + 19, `dev/mockups/nearyou-screens-mockup.html`, binding for look/layout per docs/11 § 2.8; behavior governed by this spec): no outline, no elevation and no side margin, 12 dp padding at the sides and 10 dp at the top, and a 1 dp line (`surfaceContainerHighest`) below it over the full width. The **letter avatar** (40 dp, per § "Letter avatar derivation is deterministic") stands at the left. Everything else stands in one column 10 dp to its right, in this order:

- An **identity line**, drawn by the shared `PostIdentityText`: the author's **display name** (bold), the Premium badge when it applies, the **@username handle** (sourced via a `stringResource` format — the `@` prefix is not hardcoded in Kotlin), a `·` separator and the post **time label**: the compact relative age of `created_at` per `mobile-design-system` § "Post and notification times render as relative ages". It is **one line** at every text size, and it gives way in a fixed order: the age and the badge are always shown in full; the handle is shortened first and is not drawn when less than 48 dp is left for it; only then is the display name shortened, with an ellipsis.
- The post **content** text.
- An optional **attached image**: when the card model supplies a non-null `imageUrl`, the card SHALL render the image below the content via the async image loader (Coil 3), as wide as the column, with rounded corners, an aspect-ratio placeholder and graceful failure (no error chrome) per the docs/02 § 6 delivery rules — no preload during scroll, on-screen render only. The image element SHALL carry a meaningful `contentDescription` sourced via `stringResource` (an accessibility alt-text label for the attached post image — not a hardcoded literal, not null/empty). When `imageUrl` is null the card renders no image element.
- A **location line**: the coral location pin (tint `locationPin`) + `city_name` (when non-empty), the distance string via `DistanceRenderer.render(distanceM)` when a non-null `distanceM` is supplied (Nearby; Global supplies `null` and renders no distance), and the edited label (§ "The card shows the "Diedit" label for an edited post"), with `·` between them. The line wraps when it does not fit; nothing in it is cut off. A part that starts a new line SHALL stand there without its `·`, so no line starts or ends with a separator. When `city_name` is empty AND `distanceM` is null, the pin SHALL be omitted (no orphan pin icon), and the whole line SHALL be omitted when there is no edited label either.
- The **action row** per § "Action row renders interactive reply, send and like affordances per mockup frame 1".

The card model/API SHALL NOT accept the author UUID or raw `latitude`/`longitude` (the fields do not exist on the rendered model), so the card structurally cannot render them. The card model MAY accept a public `imageUrl: String?` (the coordinate-independent delivery URL) — this is not PII.

#### Scenario: Identity header renders display name, handle, and time

- **GIVEN** a post with `authorDisplayName = "Raka Pratama"`, `authorUsername = "raka.jkt"`
- **WHEN** the card is rendered
- **THEN** the tree contains a node with text "Raka Pratama" AND a node whose text is the handle format applied to "raka.jkt" (renders as "@raka.jkt") AND a node with the post's time label AND the three stand on the same line

#### Scenario: The time label is the compact relative age

- **GIVEN** a post whose `created_at` is 18 minutes and 30 seconds before the device clock's now
- **WHEN** the card is rendered
- **THEN** the identity line shows "18 mnt" AND no node shows the ISO date of `created_at`

#### Scenario: Nearby variant renders city and distance; Global variant renders city only

- **WHEN** the card is rendered with `cityName = "Jakarta Selatan"`, `distanceM = 5400.0` AND again with `cityName = "Jakarta Selatan"`, `distanceM = null`
- **THEN** the first render contains the pin + "Jakarta Selatan" + `DistanceRenderer.render(5400.0)` AND the second render contains the pin + "Jakarta Selatan" and NO distance string

#### Scenario: Empty city and null distance hide the location row

- **WHEN** the card is rendered with `cityName = ""` and `distanceM = null`
- **THEN** the tree contains no location-pin icon node and no empty-string city text (no crash)

#### Scenario: Maximal-length identity stays single-line and does not break the header

- **WHEN** the card is rendered with a 50-character `authorDisplayName` and a 60-character `authorUsername` (the V2 column maxima)
- **THEN** the display name renders on one line with an ellipsis AND the handle is not drawn AND the time label is shown in full inside the row

#### Scenario: The handle gives way before the name

- **GIVEN** a display name that fits the line together with the age, and a 60-character username
- **WHEN** the card is rendered at text scale 1.0 and again at 2.0
- **THEN** in both the display name is not shortened AND the age is shown in full AND at 1.0 the handle is shortened AND at 2.0 the handle is not drawn

#### Scenario: A wrapped location line has no loose separator

- **GIVEN** a card with a city, a distance and an edited label at 320 dp width and text scale 2.0, so that the line wraps
- **WHEN** the card is rendered
- **THEN** no `·` is drawn at the start or at the end of a line AND the city, the distance and the label are shown in full

#### Scenario: Card renders the attached image when imageUrl is present, and nothing when absent

- **WHEN** the card is rendered once with a non-null `imageUrl` and once with `imageUrl = null`
- **THEN** the first render contains an async image node below the content carrying a non-empty `contentDescription` sourced from `Res.string.*` (accessibility alt text) AND the second render contains no image element

#### Scenario: Posts are flat rows without gaps

- **WHEN** a feed with two posts is rendered at 411 dp width and text scale 1.0
- **THEN** each row is as wide as the feed AND the second row starts where the first one ends AND a post with one line of text, a city and no image is less than 120 dp high

### Requirement: Letter avatar derivation is deterministic

The card's avatar SHALL be a **letter avatar** (no profile-photo capability exists yet): the initial(s) of `authorDisplayName` — the first Unicode code point of the first whitespace-separated word plus the first code point of the last word (a single-word name yields one code point), uppercased — centered on a circular container. Word splitting SHALL discard empty segments (leading/trailing/consecutive whitespace is safe), and a blank or whitespace-only display name SHALL yield empty initials — the avatar renders its container with no glyph, no crash (`users.display_name` is NOT NULL but carries no non-empty CHECK, and `PostDetailRoute` defaults the field to `""`). The container/content colors SHALL be a **deterministic** mapping from `authorUsername` (stable across recompositions, feeds, and sessions) onto the Material 3 tonal container token pairs of `NearYouTheme` (`primaryContainer`/`onPrimaryContainer`, `secondaryContainer`/`onSecondaryContainer`, `tertiaryContainer`/`onTertiaryContainer`) — never color literals. The derivation SHALL be a pure commonMain function unit-testable without composing UI.

#### Scenario: Two-word and single-word initials

- **WHEN** deriving initials for `authorDisplayName = "Budi Santoso"` and for `"Raka"`
- **THEN** the results are "BS" and "R" respectively

#### Scenario: Same username always yields the same container pair

- **WHEN** the avatar color mapping is evaluated twice for `authorUsername = "dewi.kuliner"`
- **THEN** both evaluations select the same tonal container token pair

#### Scenario: Surrogate-pair-leading names do not crash

- **WHEN** deriving initials for a display name whose first word begins with a non-BMP character (e.g. an emoji)
- **THEN** derivation returns the full first code point (no broken surrogate half, no exception)

#### Scenario: Blank and irregular-whitespace names are safe

- **WHEN** deriving initials for `""`, for `"   "`, and for `" Budi  Santoso"` (leading + consecutive spaces)
- **THEN** the first two yield empty initials (avatar container renders with no glyph, no crash) AND the third yields "BS" (empty segments discarded)

### Requirement: Card renders no author UUID and no raw coordinates

The rendered card tree SHALL NOT contain the author's `author_user_id` UUID nor any raw `latitude`/`longitude` value — only the display identity (`authorDisplayName`, the Premium badge, the @-handle), `city_name`, and the `DistanceRenderer` string represent author/location. The component SHALL NOT log post fields.

#### Scenario: UUID and coordinates absent from the rendered tree

- **GIVEN** a post authored by `author_user_id = "11111111-1111-1111-1111-111111111111"` at `latitude = -6.21`, `longitude = 106.85` with `authorUsername = "raka.jkt"`
- **WHEN** the card is rendered
- **THEN** the tree contains NO node whose text contains "11111111-1111-1111-1111-111111111111", "-6.21", or "106.85" AND contains the "@raka.jkt" handle node

### Requirement: Whole-card tap opens the detail; the identity header opens the author's profile

The card SHALL invoke a hoisted `onOpen` callback when tapped anywhere on the card OUTSIDE the identity header, the action-row affordances (reply, the optional send, like), and the optional overflow kebab (§ "Optional overflow kebab per mockup frame 1"). The **identity header** (the letter avatar, and the line with the display name, @handle and age) SHALL be a separate tap target invoking a hoisted **`onOpenProfile: () -> Unit`** callback (parameterless at the card boundary — the card holds NO author UUID; the host binds the target user id by closure, per `mobile-nearby-timeline` / `mobile-global-timeline`). Activating the identity header MUST NOT also fire the whole-card `onOpen`. For accessibility services the identity header is one element, the name line; the avatar opens the profile too but is not listed a second time. The free space to the right of the age belongs to the card, not to the identity header. The action-row affordances (§ "Action row renders interactive reply, send and like affordances per mockup frame 1") and the optional overflow kebab remain the only other interactive sub-controls. The card itself SHALL NOT hold navigation references and SHALL NOT carry or render the author UUID; navigation wiring (resolving the author id and building `ProfileRoute`) stays with the host screens per their specs. This supersedes the prior "identity is not separately tappable (no profile screen exists yet — issue [#196](https://github.com/aditrioka/nearyou-id/issues/196))" posture now that the profile screen ships (`mobile-profile`).

#### Scenario: Tapping the identity header fires onOpenProfile, not the whole-card open

- **GIVEN** a rendered card with recording `onOpen` / `onOpenProfile` callbacks
- **WHEN** the test taps on the name line, and separately on the avatar
- **THEN** `onOpenProfile` fires exactly once for each AND `onOpen` does NOT fire

#### Scenario: Tapping the card body outside identity and actions fires onOpen

- **GIVEN** a rendered card with recording `onOpen` / `onOpenProfile` / `onToggleLike` / `onReplyShortcut` / `onSendMessage` callbacks
- **WHEN** the test taps the card content region (outside the identity header and the action row)
- **THEN** `onOpen` fires exactly once AND `onOpenProfile` / `onToggleLike` / `onReplyShortcut` / `onSendMessage` do NOT fire

### Requirement: Optional overflow kebab per mockup frame 1

The card SHALL accept three optional hoisted kebab actions: a delete action (`onDelete: (() -> Unit)? = null`, `mobile-post-deletion`), a report action (`onReport: (() -> Unit)? = null`) and a block action (`onBlock: (() -> Unit)? = null`).

**Placement.** When **at least one** action is non-null, the card SHALL render an overflow kebab (`more_vert`) in the row's top right corner, on the identity line (mockup frame 1, `dev/mockups/nearyou-screens-mockup.html`): an 18dp glyph in a muted `onSurfaceVariant` treatment in a touch target of 48 by 48 dp. The identity line SHALL end before the glyph.

**Menu items.** The kebab opens a `DropdownMenu` carrying, in this order:

1. The "Hapus postingan" item (resource `post_delete_action`) iff `onDelete` is non-null, invoking `onDelete`. The own-content destructive item leads, as in the reply kebab.
2. The "Laporkan" item (resource `profile_report_action`) iff `onReport` is non-null, invoking `onReport`.
3. The "Blokir @{username}" item (resource `profile_block_action`, interpolated with the model's `authorUsername`) iff `onBlock` is non-null, invoking `onBlock`. The handle is the public display handle already on `PostCardModel`, not PII.

**No dead control.** When ALL three actions are null the kebab SHALL NOT be rendered in any form: no icon node and no disabled placeholder. A menu with zero items would be a dead control.

**Host gating.** Feed hosts supply `onDelete` only for the viewer's own posts, and `onReport` / `onBlock` only for non-authored posts. An own-post card therefore shows a kebab carrying only "Hapus postingan". A card with nothing eligible (a non-feed host, or an unresolved self id) shows no kebab; that null-gated absence is the deliberate, spec-recorded divergence from the mockup, which shows the kebab on every card.

**Tap isolation.** The kebab SHALL be a separate tap target: activating it or a menu item MUST NOT fire the whole-card `onOpen` nor the identity header's `onOpenProfile`.

**Strings and PII.** Its `contentDescription` SHALL come via `stringResource`, and no hardcoded UI string literal appears on the menu items (Compose Multiplatform Resources only). The card stays presentation-only and PII-free: all three callbacks are hoisted and parameterless, and NO author UUID is introduced on `PostCardModel`.

#### Scenario: Kebab renders and routes when a report action is supplied

- **GIVEN** a rendered card with a recording `onReport` (plus recording `onOpen` / `onOpenProfile`)
- **WHEN** the kebab is tapped and the "Laporkan" menu item is selected
- **THEN** `onReport` fires exactly once AND `onOpen` and `onOpenProfile` do NOT fire

#### Scenario: Block item renders and routes when a block action is supplied

- **GIVEN** a rendered card for author `@raka.jkt` with a recording `onBlock` (plus recording `onOpen` / `onOpenProfile`)
- **WHEN** the kebab is tapped and the "Blokir @raka.jkt" menu item is selected
- **THEN** `onBlock` fires exactly once AND `onOpen` and `onOpenProfile` do NOT fire

#### Scenario: Delete item renders and routes when a delete action is supplied

- **GIVEN** a rendered card with only a recording `onDelete` (plus recording `onOpen` / `onOpenProfile`)
- **WHEN** the kebab is tapped and the "Hapus postingan" menu item is selected
- **THEN** `onDelete` fires exactly once AND `onOpen` and `onOpenProfile` do NOT fire AND the menu showed neither "Laporkan" nor a block item

#### Scenario: Either action alone is enough for the kebab; each item is gated on its own action

- **WHEN** the card is rendered with only `onBlock` supplied (`onReport = null`, `onDelete = null`), and separately with only `onReport` supplied (`onBlock = null`, `onDelete = null`)
- **THEN** both renders show the kebab AND the first shows only the "Blokir @{username}" item (no "Laporkan", no "Hapus postingan") AND the second shows only the "Laporkan" item (no block item, no "Hapus postingan")

#### Scenario: No kebab when all actions are absent

- **WHEN** the card is rendered with `onReport = null`, `onBlock = null` and `onDelete = null` (the defaults)
- **THEN** the tree contains no kebab icon node and no overflow menu — byte-identical affordance surface to the pre-kebab card

### Requirement: The card shows the "Diedit" label for an edited post

`PostCardModel` SHALL carry an optional `editedAt: String?` (the ISO-8601 `editedAt` from the timeline / profile wire, `null` for a never-edited post). When `editedAt` is non-null the shared `PostCard` SHALL render the post-detail edited label: the `post_edit_edited_label` string resource ("Diedit %1$s") filled with the sentence-form relative age of `editedAt` (`relativeAgeLabel(editedAt, form = RelativeAgeForm.SENTENCE)`, e.g. "Diedit 5 menit lalu"), semibold in `colorScheme.primary`. It SHALL be the last part of the location line, after the city and the distance. When there is neither a city nor a distance it SHALL stand there alone, without a pin and without a separator.

The label SHALL NOT be a separate tap target: activating it falls through to the whole-card `onOpen`, which lands on post detail, where the label opens "Riwayat edit". It SHALL carry a test tag (`POST_CARD_EDITED_LABEL_TAG`). When `editedAt` is `null` the card SHALL render no label. The label SHALL use theme tokens and string resources only, with no literal copy.

#### Scenario: An edited post's card shows the Diedit label

- **WHEN** the card is composed with `editedAt` set to a timestamp 5 minutes ago, a city and a distance
- **THEN** a node tagged `POST_CARD_EDITED_LABEL_TAG` displays "Diedit 5 menit lalu" to the right of the distance on the same line

#### Scenario: The label stands alone without a location

- **WHEN** the card is composed with `editedAt` set, `cityName = ""` and `distanceM = null`
- **THEN** the label is displayed AND there is no pin

#### Scenario: An unedited post's card shows no label

- **WHEN** the card is composed with `editedAt = null`
- **THEN** no node tagged `POST_CARD_EDITED_LABEL_TAG` exists

#### Scenario: Tapping the label opens the detail, not a second action

- **WHEN** the user taps the "Diedit" label on a card
- **THEN** the card's `onOpen` fires exactly once AND neither `onToggleLike`, `onReplyShortcut` nor `onOpenProfile` fires

### Requirement: Action row renders interactive reply, send and like affordances per mockup frame 1

The card's bottom row SHALL be the interactive **action row** per the canonical mockup (frame 1, `dev/mockups/nearyou-screens-mockup.html`, binding for look/layout per docs/11 § 2.8). The three glyphs SHALL stand at equal distances on fixed places: the reply glyph starts at the left edge of the content column, the like glyph is centered in the column, the send glyph ends at its right edge. A glyph SHALL NOT move when a count appears or when the send affordance is missing. In order:

- A **reply affordance** (left): the reply icon + the `replyCount` value rendered as ONE tappable unit, invoking a hoisted `onReplyShortcut: () -> Unit` callback. A count of zero SHALL show no number.
- A **like affordance** (middle): the like icon — filled + `locationPin`-tinted when `likedByViewer = true`, outlined + `onSurfaceVariant`-muted otherwise (keeping the filled/outlined like-icon test tags) — and, to its right, the `likeCount` of the model in the same color, invoking a hoisted `onToggleLike: () -> Unit` callback. `PostCardModel.likeCount: Int? = null` is optional: `null` (not known) and zero SHALL show no number.
- An optional **send affordance** (right — present only when the host supplies `onSendMessage`, see § "Send-message card action opens a chat with the author"): the outlined `send` glyph, `onSurfaceVariant`-muted, invoking the hoisted `onSendMessage: (() -> Unit)?` callback.

Every host SHALL fill `likeCount` from the post it lists (`post-likes` § "The app shows the like count of every post it lists"), so the number is there on the first paint and changes together with the like icon.

Every rendered affordance SHALL be a real interactive control: click semantics with press indication (ripple), touch targets of at least 48 by 48 dp around a 20 dp glyph, and a `contentDescription` sourced via `stringResource`. The like affordance SHALL additionally expose its toggled state to accessibility services — state-bearing semantics (toggleable/`stateDescription` or a state-dependent content description, all strings via `stringResource`) — so the liked/not-liked state is announced, not visual-only. A shown count SHALL be part of the spoken label and be said once. The liked state MUST NOT be communicated by color alone — the filled-vs-outlined icon shape carries it visually and the accessible state carries it non-visually. Activating an affordance MUST NOT trigger the whole-card `onOpen`. The card stays presentation-only: every callback is hoisted; the card holds no like state machine, no chat or repository reference, and no navigation reference — the rendered like state remains driven solely by the `likedByViewer` value on the supplied model.

#### Scenario: Action row exposes exactly two click targets and routes them to the right callbacks

- **GIVEN** a rendered card with `onReport = null`, `onSendMessage = null` and recording `onOpen` / `onToggleLike` / `onReplyShortcut` callbacks
- **WHEN** the semantics tree is inspected, then the like affordance is tapped, then the reply affordance is tapped
- **THEN** the tree contains exactly four clickable nodes (the card itself, the identity header — § "Whole-card tap opens the detail; the identity header opens the author's profile" — the like affordance, and the reply affordance) AND the like tap fires `onToggleLike` exactly once with `onOpen` NOT fired AND the reply tap fires `onReplyShortcut` exactly once with `onOpen` NOT fired

#### Scenario: A supplied send action adds exactly the send affordance at the right edge

- **GIVEN** a rendered card with a non-null recording `onSendMessage`, `onReport = null`, and recording `onOpen` / `onOpenProfile`
- **WHEN** the semantics tree is inspected, then the send affordance is tapped
- **THEN** the tree contains exactly five clickable nodes (the card, the identity header, the reply, send and like affordances) AND the order from left to right is reply, like, send AND the tap fires `onSendMessage` exactly once with `onOpen` and `onOpenProfile` NOT fired

#### Scenario: A supplied report action adds exactly the kebab as a fifth click target

- **GIVEN** a rendered card with a non-null `onReport`, `onSendMessage = null` and recording callbacks
- **WHEN** the semantics tree is inspected (menu closed)
- **THEN** the interactive targets are exactly five: the card itself, the identity header, the like affordance, the reply affordance, and the overflow kebab (§ "Optional overflow kebab per mockup frame 1")

#### Scenario: Liked state switches the like affordance treatment

- **WHEN** the card is rendered with `likedByViewer = true` and again with `false`
- **THEN** the like affordance shows the filled/accent (`locationPin`) variant in the first render and the outlined/muted variant in the second

#### Scenario: Counts show only when there is something to count

- **WHEN** the card is rendered with `replyCount = 4` and `likeCount = 12`, then with both zero, then with `likeCount = null`
- **THEN** the first render shows "4" in the reply affordance and "12" in the like affordance AND the second shows no number AND the third shows no number in the like affordance

#### Scenario: The glyphs keep equal distances

- **WHEN** the card is rendered at 360 dp and at 411 dp width with a send action, with counts and without
- **THEN** the distance from the reply glyph to the like glyph equals the distance from the like glyph to the send glyph AND the reply glyph starts at the left edge of the content text AND no glyph moves between the renders of one width

#### Scenario: Every target is at least 48 dp

- **WHEN** the card is rendered with all actions, without counts
- **THEN** the reply, like, send and kebab targets are each at least 48 by 48 dp AND none of the first three overlaps another

#### Scenario: Affordances carry stringResource content descriptions

- **WHEN** the card is rendered with a send action and the like, send and reply affordance nodes are inspected
- **THEN** each exposes a content description resolved from a `Res.string` entry (the send affordance's is `chat_send`, "Kirim pesan") AND no hardcoded UI string literal appears in `PostCard.kt` (Compose Multiplatform Resources only, unchanged)

#### Scenario: The like affordance announces its toggled state

- **WHEN** the card is rendered with `likedByViewer = true` and again with `false`, inspecting the like affordance's accessibility semantics
- **THEN** the two renders expose distinguishable accessible state (toggle state / state description / state-dependent description — sourced via `stringResource`), so the liked state is not visual-only

### Requirement: Send-message card action opens a chat with the author

The card SHALL accept an optional hoisted `onSendMessage: (() -> Unit)? = null`. When it is non-null the action row SHALL render the send affordance at its right edge, after like (frame 1's `send` glyph: the outlined `ic_send` drawable at 20dp, `onSurfaceVariant`-tinted, ≥48dp touch target, `contentDescription` from `Res.string.chat_send`). When it is null the card SHALL render no send affordance in any form — no icon node, no disabled placeholder, no third action slot — since an unwired send control would be a dead control.

The callback is parameterless at the card boundary: the card carries no author UUID, and the host binds the recipient and the post by closure. Hosts supply the action only for posts the viewer did not author (`mobile-chat-embedded-posts` § "A post card's send action opens the author's chat with the post pending"), so an own-post card shows reply and like only.

This fulfils the deferral previously recorded here and tracked by GitHub issue [#238](https://github.com/aditrioka/nearyou-id/issues/238) `mobile-post-card-send-message-action`, which this change closes.

#### Scenario: Send affordance renders only when an action is supplied

- **WHEN** the card is rendered once with a non-null `onSendMessage` and once with `onSendMessage = null`
- **THEN** the first render contains exactly one send affordance node AND the second contains none (no icon node, no disabled control)

#### Scenario: Send affordance uses the frame-1 glyph and treatment

- **WHEN** the card is rendered with a non-null `onSendMessage`
- **THEN** the send affordance draws the outlined `send` glyph tinted `onSurfaceVariant` AND its touch target is at least 48dp in both dimensions

### Requirement: The card shows the Premium badge next to a Premium author's name

`PostCardModel` SHALL carry `authorIsPremium: Boolean = false`. When it is `true`, the identity header SHALL render the shared `PremiumBadgeIcon` (the `ic_premium_star` glyph in the `primary` tint, `contentDescription` from `profile_premium_badge_icon_description`, "Akun Premium") directly after the display name, 4 dp apart and vertically centred on it. When it is `false` the card SHALL render no badge.

The badge SHALL be drawn by the shared `PostIdentityText`, so the post card and the search result card cannot differ. The chat shared-post card uses the same component and SHALL NOT show the badge: its snapshot has no live subscription state.

A long name SHALL give way to the badge and to the age, not the reverse: the display name stays on one line, takes only the width that is left, and ends in an ellipsis. This SHALL hold at large font sizes. The name's colour SHALL stay `onSurface`; the tinted name in mockup frames 1 and 7 belongs to the tenure tiers, which are not shipped.

The badge SHALL NOT be a tap target of its own. Inside the tappable identity header it is read by a screen reader as part of the author: the name, then "Akun Premium", then the handle (also when there is no room to draw it), and the age.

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

### Requirement: Feed cards follow what happened to their post on another screen

The Nearby, Following and Global feeds SHALL apply a confirmed change to a post to the row they already hold, without a refetch and without a pull to refresh. The changes travel through the app-wide `PostChanges` log (`docs/11-Engineering-Standards.md` §2.3). They are:

- a like or unlike the server confirmed, from any screen;
- an edit the server saved (the new content);
- a reply the viewer sent or deleted on post detail (the new reply count);
- post detail's fresh read of the post (content, `edited_at`, like state, like count, reply count), with the server's values and not the ones the screen shows.

Rules:
- A write that fails SHALL NOT change a feed row.
- A reply that is confirmed after post detail closed SHALL still reach the feeds.
- A change SHALL apply to a page that was requested before the change and arrives after it. It SHALL NOT apply to a page requested after it: that page already carries the server's newer values.
- The same like recorded twice SHALL count once.
- A fresh read SHALL leave out a part that was written while the read ran.
- A reply count SHALL be sent to the feeds only when a real one is known: a post opened from a chat card or a search fallback has none until its fresh read.

#### Scenario: Reply, like and edit show on return to Beranda

- **GIVEN** a feed row for a post with 12 likes and 2 replies
- **WHEN** the viewer opens the post, likes it, replies once, edits it, and goes back
- **THEN** the row shows 13 likes in the liked state, 3 replies and the new content AND the feed made no new request

#### Scenario: A refresh wins over older changes

- **GIVEN** a reply count of 3 was applied to a row
- **WHEN** the feed is refreshed and the server returns 9
- **THEN** the row shows 9

#### Scenario: A failed write leaves the feed alone

- **WHEN** a like or a reply deletion started on post detail fails
- **THEN** the feed row keeps its counts
