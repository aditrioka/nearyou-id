## RENAMED Requirements

- FROM: `### Requirement: This change does not add a timeline-card edited indicator`
- TO: `### Requirement: Timeline cards surface the edited state through the shared post card`

## MODIFIED Requirements

### Requirement: Timeline cards surface the edited state through the shared post card

The edited state SHALL NOT be a post-detail-only surface. The Nearby, Following and Global timeline cards, and the profile list cards that reuse the same shared card, SHALL show the same "Diedit [relative time]" label as post detail whenever the post has edit history. That label is the `post_edit_edited_label` string with the sentence-form relative age of the most recent edit. Its source SHALL be the per-post `editedAt` that the timeline and profile list reads project (`nearby-timeline`, `following-timeline`, `global-timeline`, `profile-post-lists`). That projection SHALL come from the same shared `MAX(post_edits.edited_at)` fragment that `single-post-read` uses, so a card and its post detail never disagree about whether a post is edited. The card label opens post detail through the whole-card tap; the "Riwayat edit" history stays a post-detail affordance. Rendering is owned by `mobile-post-card` § "The card shows the \"Diedit\" label for an edited post". This supersedes the deferral tracked by issue #338.

#### Scenario: An edited post shows Diedit on its timeline card and on post detail

- **GIVEN** a post with edit history is returned by a Nearby, Following or Global read
- **WHEN** the feed renders its card and the viewer then opens it
- **THEN** the card shows the "Diedit" label AND post detail shows the "Diedit" label for the same most recent edit

#### Scenario: A never-edited post shows no Diedit label on its card

- **GIVEN** a post with no edit history is returned by a Nearby, Following or Global read
- **WHEN** the feed renders its card
- **THEN** the card shows no "Diedit" label
