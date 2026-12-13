## ADDED Requirements

### Requirement: The card shows the "Diedit" label for an edited post

`PostCardModel` SHALL carry an optional `editedAt: String?` (the ISO-8601 `editedAt` from the timeline / profile wire, `null` for a never-edited post). When `editedAt` is non-null the shared `PostCard` SHALL render the post-detail edited label: the `post_edit_edited_label` string resource ("Diedit %1$s") filled with the sentence-form relative age of `editedAt` (`relativeAgeLabel(editedAt, form = RelativeAgeForm.SENTENCE)`, e.g. "Diedit 5 menit lalu"), styled `bodySmall` in `colorScheme.primary` like the post-detail label. It SHALL sit below the location meta row and above the action row, with a 4 dp gap under the meta row, or a 12 dp gap under the content/image when the meta row is omitted.

The label SHALL NOT be a separate tap target: activating it falls through to the whole-card `onOpen`, which lands on post detail, where the label opens "Riwayat edit". It SHALL carry a test tag (`POST_CARD_EDITED_LABEL_TAG`). When `editedAt` is `null` the card SHALL render no label and stay identical to the pre-change card. The label SHALL use theme tokens and string resources only, with no new string key and no literal copy. The mockup board has no card-level edited marker, so post detail is the visual reference (docs/11 § 2.8).

#### Scenario: An edited post's card shows the Diedit label

- **WHEN** the card is composed with `editedAt` set to a timestamp 5 minutes ago
- **THEN** a node tagged `POST_CARD_EDITED_LABEL_TAG` displays "Diedit 5 menit lalu"

#### Scenario: An unedited post's card shows no label

- **WHEN** the card is composed with `editedAt = null`
- **THEN** no node tagged `POST_CARD_EDITED_LABEL_TAG` exists

#### Scenario: Tapping the label opens the detail, not a second action

- **WHEN** the user taps the "Diedit" label on a card
- **THEN** the card's `onOpen` fires exactly once AND neither `onToggleLike`, `onReplyShortcut` nor `onOpenProfile` fires
