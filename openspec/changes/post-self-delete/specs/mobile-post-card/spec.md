## MODIFIED Requirements

### Requirement: Optional overflow kebab per mockup frame 1

The card SHALL accept three optional hoisted kebab actions: a delete action (`onDelete: (() -> Unit)? = null`, `mobile-post-deletion`), a report action (`onReport: (() -> Unit)? = null`) and a block action (`onBlock: (() -> Unit)? = null`).

**Placement.** When **at least one** action is non-null, the card SHALL render an overflow kebab (`more_vert`) trailing the identity header row. This is the mockup frame-1 `.post .head .more` placement (`dev/mockups/nearyou-screens-mockup.html`): a 20dp glyph in a muted `onSurfaceVariant` treatment, with the M3 `IconButton` owning the ≥48dp touch metrics.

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
