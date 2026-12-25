## ADDED Requirements

### Requirement: Post-detail follows a save that ends after the editor was closed

Leaving the editor does not cancel a save on its way, so the save can end after post-detail has read the post. Post-detail SHALL then show the saved text and read the post again for the "Diedit" label. A read that ran while the save ended SHALL NOT bring the old text or the old label state back. When the second read fails, the saved text SHALL stay.

#### Scenario: The save ends after the read

- **GIVEN** the viewer closed the editor during a save, and post-detail has read the post with the old text
- **WHEN** the save succeeds
- **THEN** post-detail shows the new text, reads the post once more, and shows the "Diedit" label

#### Scenario: The save ends during the read

- **WHEN** the save succeeds while post-detail's read is on its way, and that read answers with the old text
- **THEN** post-detail shows the new text

#### Scenario: The second read fails

- **WHEN** the save succeeds after post-detail's read and the next read fails
- **THEN** post-detail shows the new text

#### Scenario: The post is open on two pages

- **GIVEN** two open post-detail pages of the same post
- **WHEN** a save succeeds and both pages read the post
- **THEN** both show the new text and the "Diedit" label, whichever read answers first

#### Scenario: Another post or another kind of change

- **WHEN** an edit of another post, or a like of this post, is recorded
- **THEN** post-detail does not read the post again
