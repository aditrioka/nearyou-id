## MODIFIED Requirements

### Requirement: Tapping the context card navigates to the live post

Tapping a context card whose `embedded_post_id` is non-null SHALL navigate to the post-detail screen for that post id, where the tapping viewer's live visibility rules apply (a blocked author yields the post-detail constant-404 state; a since-deleted post yields the not-found state). The card itself SHALL NOT bypass the viewer's live rules. The recipient-side card is NOT redacted by the recipient's own block of the author — the snapshot is static relayed content the sender chose to send (the same model as pasting quoted text); only live navigation re-applies the tapper's rules, so the card grants no live access to a blocked author's content.

The post SHALL open at once from the snapshot, without a request before it. The snapshot does not hold the like state, the counts and the image, so these SHALL come from post-detail's own freshness read (`mobile-post-detail` § "The freshness read brings the like state, the counts and the image").

#### Scenario: Tapping a live-post card opens post-detail
- **GIVEN** a context card with a non-null `embedded_post_id = P`
- **WHEN** the user taps it
- **THEN** the app navigates to post-detail for P (which resolves under the viewer's own live rules)

#### Scenario: The opened post shows its real state
- **GIVEN** a context card for a post with an image, 3 replies and 13 likes, one of them the viewer's
- **WHEN** the viewer taps the card and post-detail has read the post
- **THEN** it shows a filled heart with "13", "3 balasan" and the image
