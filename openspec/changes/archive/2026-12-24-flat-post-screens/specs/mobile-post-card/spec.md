## MODIFIED Requirements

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
