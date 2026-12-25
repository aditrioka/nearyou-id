## MODIFIED Requirements

### Requirement: Admin can list data-export requests

The admin panel SHALL serve `GET /admin/data-exports` — a keyset-paginated, newest-`requested_at`-first list of `data_export_requests` rows joined to `users` for the requester's username. Each row SHALL surface, per admin mockup frame 16: the requester **username** (deep-linking to `/admin/users?q=<username>`), the **requested-at** timestamp in UTC, the request **status**, and a **delivered-via** indicator. Status SHALL be surfaced with the labels `pending → QUEUED`, `processing → RUNNING`, `ready → DELIVERED`, `expired → EXPIRED`, `failed → FAILED`; the delivered-via cell SHALL show the `data_export_ready` notification only for a `ready`/`DELIVERED` row and `—` otherwise. While the server stores no email address for a user (`account-data-export`), no text of the queue SHALL name email as a delivery channel: neither the page description, nor the delivered-via cell, nor the outcome message of a trigger. The read SHALL be served by the existing `data_export_requests` indexes (no new index, no Flyway migration). The endpoint SHALL render via HTMX with a plain-`GET` fallback that returns a complete HTML page, and SHALL HTML-escape all user-derived text. Any authenticated admin role MAY read.

#### Scenario: Authenticated admin sees the paginated queue newest-first
- **WHEN** an authenticated admin opens `GET /admin/data-exports` and three requests exist with distinct `requested_at` values
- **THEN** the page lists all three ordered newest-`requested_at`-first, each showing username, requested-at (UTC), and the mapped status label

#### Scenario: Status labels map from the five DB statuses
- **WHEN** rows exist with `status` `pending`, `processing`, `ready`, `expired`, `failed`
- **THEN** they render as `QUEUED`, `RUNNING`, `DELIVERED`, `EXPIRED`, `FAILED` respectively AND only the `ready` row's delivered-via cell shows the notification indicator

#### Scenario: Username deep-links to the user lookup
- **WHEN** a row is rendered for a request by user `sari.menyapa`
- **THEN** the username is a link to `/admin/users?q=sari.menyapa`

#### Scenario: Plain-GET fallback renders without HTMX
- **WHEN** `GET /admin/data-exports` is requested without the HTMX request header
- **THEN** a complete standalone HTML page is returned (not an HTMX fragment) listing the same rows

#### Scenario: Unauthenticated request is rejected by the admin gate
- **WHEN** `GET /admin/data-exports` is requested without a valid `__Host-admin_session`
- **THEN** the request is denied by the admin authentication gate (redirect to login / 401), exposing no queue data

#### Scenario: No text says that an export was emailed
- **GIVEN** a `ready` request and a `failed` request
- **WHEN** an admin opens `GET /admin/data-exports`, and then triggers a re-run of the `failed` request that delivers
- **THEN** the page description and the delivered-via cell name the `data_export_ready` notification and no email AND the outcome message says "delivered (in-app notification)"

### Requirement: The admin panel never exposes export contents

The Data Export Queue SHALL surface request **status and requester identity only** — it MUST NOT render the export archive contents, the `r2_object_key`, or the signed download URL (the archive is the requester's own personal data, delivered only to them via a short-lived signed link). The read projection MUST exclude object-key / signed-URL values from any rendered output.

#### Scenario: A delivered row shows status but no download link or object key
- **WHEN** a `ready` request with a populated `r2_object_key` and `download_expires_at` is rendered
- **THEN** the row shows `DELIVERED` + the notification indicator AND contains no download URL, signed link, or `r2_object_key` value anywhere in the response
