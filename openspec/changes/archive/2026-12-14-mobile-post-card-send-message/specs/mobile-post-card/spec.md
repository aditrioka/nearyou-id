# mobile-post-card (delta)

## RENAMED Requirements

- FROM: `### Requirement: Action row renders interactive reply and like affordances per mockup frame 1`
- TO: `### Requirement: Action row renders interactive reply, send and like affordances per mockup frame 1`

- FROM: `### Requirement: Send-message card action is deferred`
- TO: `### Requirement: Send-message card action opens a chat with the author`

## MODIFIED Requirements

### Requirement: Action row renders interactive reply, send and like affordances per mockup frame 1

The card's bottom row SHALL be the interactive **action row** per the canonical mockup (frame 1, `dev/mockups/nearyou-screens-mockup.html`, binding for look/layout per docs/11 § 2.8 — values are dp intent on the 4dp grid; the M3 affordance owns its metrics). In order:

- A **reply affordance** (left): the reply icon + the `replyCount` value rendered as ONE tappable unit, invoking a hoisted `onReplyShortcut: () -> Unit` callback.
- An optional **send affordance** (middle — present only when the host supplies `onSendMessage`, see § "Send-message card action opens a chat with the author"): the outlined `send` glyph, `onSurfaceVariant`-muted, invoking the hoisted `onSendMessage: (() -> Unit)?` callback.
- A **like affordance** (the row's last action): the like icon ONLY — filled + `locationPin`-tinted when `likedByViewer = true`, outlined + `onSurfaceVariant`-muted otherwise (the existing treatment, keeping the existing filled/outlined like-icon test tags) — invoking a hoisted `onToggleLike: () -> Unit` callback. NO numeric like count is rendered: the timeline wire carries no like count — the known, deliberate divergence from the mockup's `favorite 12` action, carried over from the replaced counts-row requirement.

Every rendered affordance SHALL be a real interactive control: click semantics with press indication (ripple), minimum 48dp touch targets (the M3 minimum — the mockup's 20dp glyph + 8dp padding is dp intent, not the touch contract), and a `contentDescription` sourced via `stringResource`. The like affordance SHALL additionally expose its toggled state to accessibility services — state-bearing semantics (toggleable/`stateDescription` or a state-dependent content description, all strings via `stringResource`) — so the liked/not-liked state is announced, not visual-only. The liked state MUST NOT be communicated by color alone — the filled-vs-outlined icon shape carries it visually and the accessible state carries it non-visually. Activating an affordance MUST NOT trigger the whole-card `onOpen`. The card stays presentation-only: every callback is hoisted; the card holds no like state machine, no chat or repository reference, and no navigation reference — the rendered like state remains driven solely by the `likedByViewer` value on the supplied model.

#### Scenario: Action row exposes exactly two click targets and routes them to the right callbacks

- **GIVEN** a rendered card with `onReport = null`, `onSendMessage = null` and recording `onOpen` / `onToggleLike` / `onReplyShortcut` callbacks
- **WHEN** the semantics tree is inspected, then the like affordance is tapped, then the reply affordance is tapped
- **THEN** the tree contains exactly four clickable nodes (the card itself, the identity header — § "Whole-card tap opens the detail; the identity header opens the author's profile" — the like affordance, and the reply affordance) AND the like tap fires `onToggleLike` exactly once with `onOpen` NOT fired AND the reply tap fires `onReplyShortcut` exactly once with `onOpen` NOT fired

#### Scenario: A supplied send action adds exactly the send affordance between reply and like

- **GIVEN** a rendered card with a non-null recording `onSendMessage`, `onReport = null`, and recording `onOpen` / `onOpenProfile`
- **WHEN** the semantics tree is inspected, then the send affordance is tapped
- **THEN** the tree contains exactly five clickable nodes (the card, the identity header, the reply, send and like affordances) AND the send affordance sits horizontally between the reply and like affordances AND the tap fires `onSendMessage` exactly once with `onOpen` and `onOpenProfile` NOT fired

#### Scenario: A supplied report action adds exactly the kebab as a fifth click target

- **GIVEN** a rendered card with a non-null `onReport`, `onSendMessage = null` and recording callbacks
- **WHEN** the semantics tree is inspected (menu closed)
- **THEN** the interactive targets are exactly five: the card itself, the identity header, the like affordance, the reply affordance, and the overflow kebab (§ "Optional overflow kebab per mockup frame 1")

#### Scenario: Liked state switches the like affordance treatment

- **WHEN** the card is rendered with `likedByViewer = true` and again with `false`
- **THEN** the like affordance shows the filled/accent (`locationPin`) variant in the first render and the outlined/muted variant in the second

#### Scenario: Reply affordance shows the reply count and no like count is rendered

- **GIVEN** a post with `replyCount = 4`
- **WHEN** the card is rendered
- **THEN** the reply affordance contains the text "4" AND the action row contains no other numeric count node (no like count anywhere on the card)

#### Scenario: Affordances carry stringResource content descriptions

- **WHEN** the card is rendered with a send action and the like, send and reply affordance nodes are inspected
- **THEN** each exposes a content description resolved from a `Res.string` entry (the send affordance's is `chat_send`, "Kirim pesan") AND no hardcoded UI string literal appears in `PostCard.kt` (Compose Multiplatform Resources only, unchanged)

#### Scenario: The like affordance announces its toggled state

- **WHEN** the card is rendered with `likedByViewer = true` and again with `false`, inspecting the like affordance's accessibility semantics
- **THEN** the two renders expose distinguishable accessible state (toggle state / state description / state-dependent description — sourced via `stringResource`), so the liked state is not visual-only

### Requirement: Send-message card action opens a chat with the author

The card SHALL accept an optional hoisted `onSendMessage: (() -> Unit)? = null`. When it is non-null the action row SHALL render the send affordance between reply and like (frame 1's `send` glyph: the outlined `ic_send` drawable at 20dp, `onSurfaceVariant`-tinted, ≥48dp touch target, `contentDescription` from `Res.string.chat_send`). When it is null the card SHALL render no send affordance in any form — no icon node, no disabled placeholder, no third action slot — since an unwired send control would be a dead control.

The callback is parameterless at the card boundary: the card carries no author UUID, and the host binds the recipient and the post by closure. Hosts supply the action only for posts the viewer did not author (`mobile-chat-embedded-posts` § "A post card's send action opens the author's chat with the post pending"), so an own-post card shows reply and like only.

This fulfils the deferral previously recorded here and tracked by GitHub issue [#238](https://github.com/aditrioka/nearyou-id/issues/238) `mobile-post-card-send-message-action`, which this change closes.

#### Scenario: Send affordance renders only when an action is supplied

- **WHEN** the card is rendered once with a non-null `onSendMessage` and once with `onSendMessage = null`
- **THEN** the first render contains exactly one send affordance node AND the second contains none (no icon node, no disabled control)

#### Scenario: Send affordance uses the frame-1 glyph and treatment

- **WHEN** the card is rendered with a non-null `onSendMessage`
- **THEN** the send affordance draws the outlined `send` glyph tinted `onSurfaceVariant` AND its touch target is at least 48dp in both dimensions

### Requirement: Whole-card tap opens the detail; the identity header opens the author's profile

The card SHALL invoke a hoisted `onOpen` callback when tapped anywhere on the card OUTSIDE the identity header, the action-row affordances (reply, the optional send, like), and the optional overflow kebab (§ "Optional overflow kebab per mockup frame 1"). The **identity header** (the letter avatar + display name + @handle region) SHALL be a separate tap target invoking a hoisted **`onOpenProfile: () -> Unit`** callback (parameterless at the card boundary — the card holds NO author UUID; the host binds the target user id by closure, per `mobile-nearby-timeline` / `mobile-global-timeline`). Activating the identity header MUST NOT also fire the whole-card `onOpen`. The action-row affordances (§ "Action row renders interactive reply, send and like affordances per mockup frame 1") and the optional overflow kebab remain the only other interactive sub-controls. The card itself SHALL NOT hold navigation references and SHALL NOT carry or render the author UUID; navigation wiring (resolving the author id and building `ProfileRoute`) stays with the host screens per their specs. This supersedes the prior "identity is not separately tappable (no profile screen exists yet — issue [#196](https://github.com/aditrioka/nearyou-id/issues/196))" posture now that the profile screen ships (`mobile-profile`).

#### Scenario: Tapping the identity header fires onOpenProfile, not the whole-card open

- **GIVEN** a rendered card with recording `onOpen` / `onOpenProfile` callbacks
- **WHEN** the test taps on the avatar/display-name/handle identity region
- **THEN** `onOpenProfile` fires exactly once AND `onOpen` does NOT fire

#### Scenario: Tapping the card body outside identity and actions fires onOpen

- **GIVEN** a rendered card with recording `onOpen` / `onOpenProfile` / `onToggleLike` / `onReplyShortcut` / `onSendMessage` callbacks
- **WHEN** the test taps the card content region (outside the identity header and the action row)
- **THEN** `onOpen` fires exactly once AND `onOpenProfile` / `onToggleLike` / `onReplyShortcut` / `onSendMessage` do NOT fire
