## ADDED Requirements

### Requirement: The redaction page renders a flag-for-review form

The owner/admin redaction page (`GET /admin/chat-messages/{id}`) SHALL render a "Flag for review" plain POST form to `/admin/moderation-queue/flag` (capability `admin-moderation-queue`). The form SHALL carry hidden `target_type=chat_message` and `target_id=<id>`, a required `note` input limited to 500 characters with a hint not to quote the message, and the session CSRF token as a `_csrf` hidden field. The form SHALL render whether or not the message is already redacted. It SHALL sit outside the swappable `#redaction-panel` fragment, so an HTMX redaction swap neither removes it nor needs to re-issue its CSRF token. Rendering the form SHALL write nothing.

#### Scenario: The redaction page offers the flag form
- **GIVEN** an authenticated `owner` session AND a chat message `<M>`
- **WHEN** `GET /admin/chat-messages/<M>` is served
- **THEN** the body SHALL contain a form posting to `/admin/moderation-queue/flag` with hidden `target_type` = `chat_message` and `target_id` = `<M>`, a `note` input and a non-empty `_csrf` hidden field

#### Scenario: A redacted message still offers the flag form
- **GIVEN** an authenticated `owner` session AND a chat message `<M>` that is already redacted
- **WHEN** `GET /admin/chat-messages/<M>` is served
- **THEN** the body SHALL contain the flag form with hidden `target_id` = `<M>`

#### Scenario: The flag form is outside the swapped redaction panel
- **GIVEN** an authenticated `admin` session with a valid CSRF token AND an unredacted chat message `<M>`
- **WHEN** the admin redacts `<M>` with `HX-Request: true`
- **THEN** the returned `#redaction-panel` fragment SHALL NOT contain a form posting to `/admin/moderation-queue/flag` (the page's flag form, outside the panel, stays in place)
