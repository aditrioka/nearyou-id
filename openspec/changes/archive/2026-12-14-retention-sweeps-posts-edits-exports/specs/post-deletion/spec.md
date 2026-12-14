## MODIFIED Requirements

### Requirement: Moderation evidence survives a self-delete

A self-delete SHALL only set `deleted_at`. The row, its `post_edits` history, its `reports` and its `moderation_queue` rows SHALL be retained, so admin moderation keeps working on a reported post its author later deleted:

- The admin report queue SHALL still list the report.
- The report's action user SHALL still resolve to the post author (the queue reads raw `posts`).
- A CSAM takedown of an image the author's already-deleted post carries still resolves that post as the affected post (`csam-detection` § "`POST /internal/csam-webhook` executes the fixed-policy takedown", step 2), as long as the post has not yet been purged.

The row is hard-deleted only by the `scheduled-retention-cleanup` soft-deleted post purge, 30 days after `deleted_at` (`docs/06` § Retention Policy). The purge holds the post while it, or one of its replies, has a `pending` report or a `pending` moderation-queue row other than `csam_detected`, so evidence under review survives past 30 days. Once purged, the post's `reports` and `moderation_queue` rows are kept under their own retention windows, with a dangling `target_id`.

#### Scenario: A reported post deleted by its author stays actionable in the admin queue
- **GIVEN** user B reported A's post P AND A then deleted P via `DELETE /api/v1/posts/{P}`
- **WHEN** an admin lists the report queue
- **THEN** the report on P is listed AND its resolved action user is A

#### Scenario: A pending report keeps a self-deleted post past the 30-day purge
- **GIVEN** user B reported A's post P AND A deleted P more than 30 days ago AND B's report is still `pending`
- **WHEN** the retention worker runs
- **THEN** P still exists AND the report queue still resolves its action user to A
