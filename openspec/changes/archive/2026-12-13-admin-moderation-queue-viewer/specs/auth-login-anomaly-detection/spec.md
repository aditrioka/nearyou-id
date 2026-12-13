## RENAMED Requirements

- FROM: `### Requirement: The admin anomaly-review surface is explicitly deferred`
- TO: `### Requirement: Anomaly rows are reviewed in the admin moderation-queue viewer`

## MODIFIED Requirements

### Requirement: Anomaly rows are reviewed in the admin moderation-queue viewer

The `target_type='user'` + `trigger='anomaly_detection'` `moderation_queue` rows this capability writes SHALL be reviewable in the `admin-moderation-queue` viewer (`GET /admin/moderation-queue`, filterable by `trigger=anomaly_detection`), which renders the row's non-PII `notes`, deep-links to the flagged user in `/admin/users`, and resolves the row through `POST /admin/moderation-queue/{id}/resolve`: `keep` dismisses it with no enforcement, and the author resolutions (`suspend_author_7d`, `ban_author`, `shadow_ban_author`) act on the flagged user. This capability itself SHALL NOT add any admin HTML/Pebble/HTMX surface, and SHALL NOT introduce a `reports` row for an anomaly (the signal is a `moderation_queue` row, not a user-submitted report). The `admin-operational-dashboard` anomaly spike-alert banner stays in that capability's deferred cluster.

#### Scenario: An anomaly row is visible and dismissable in the admin viewer
- **GIVEN** a user flagged by the sweep, with a `pending` `anomaly_detection` row and no `reports` row
- **WHEN** an authenticated admin opens `GET /admin/moderation-queue?trigger=anomaly_detection`
- **THEN** the row SHALL be listed with its `notes`
- **AND WHEN** a write-role admin resolves it with `resolution=keep`
- **THEN** the row SHALL be `resolved` AND the user's ban and shadow-ban state SHALL be unchanged

#### Scenario: The sweep writes no report row
- **WHEN** the sweep records an anomaly
- **THEN** it writes no `reports` row for the anomaly
