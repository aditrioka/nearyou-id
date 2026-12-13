## ADDED Requirements

### Requirement: Moderation-queue quick-link card

The dashboard SHALL render, in the quick-links row next to the scaffold's Report queue card, a "Moderation queue" card showing the count of `moderation_queue` rows with `status = 'pending'` in the `admin-moderation-queue` scope (every trigger except `username_flagged` and `csam_detected`) and the relative age of the oldest such row, linking to `/admin/moderation-queue?status=pending`. With no pending in-scope row it SHALL render a zero count and the empty placeholder for the age. Like every dashboard widget it is read-only and viewable by any admin role.

#### Scenario: The card counts pending in-scope rows only
- **GIVEN** an authenticated session AND 2 `pending` `area_spam` rows, 1 `resolved` `area_spam` row, 1 `pending` `username_flagged` row, and 1 `pending` `csam_detected` row
- **WHEN** `GET /admin/` is served
- **THEN** the Moderation queue card SHALL show a pending count of 2 AND link to `/admin/moderation-queue?status=pending`

#### Scenario: Zero-state renders a zero count
- **GIVEN** an authenticated session AND no `pending` in-scope `moderation_queue` row
- **WHEN** `GET /admin/` is served
- **THEN** the Moderation queue card SHALL show a pending count of 0 and the empty placeholder for the oldest age
