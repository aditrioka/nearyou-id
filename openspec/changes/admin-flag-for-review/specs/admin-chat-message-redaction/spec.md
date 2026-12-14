## ADDED Requirements

### Requirement: The redaction page renders a flag-for-review form

The owner/admin redaction page (`GET /admin/chat-messages/{id}`) SHALL render a "Flag for review" plain POST form to `/admin/moderation-queue/flag` (capability `admin-moderation-queue`). The form SHALL carry hidden `target_type=chat_message` and `target_id=<id>`, a required `note` input limited to 500 characters with a hint not to quote the message, and the session CSRF token as a `_csrf` hidden field. The form SHALL render whether or not the message is already redacted. It SHALL also render, with the CSRF token populated, in the panel fragment returned after an HTMX redaction, so the fragment's plain form works without a reload. Rendering the form SHALL write nothing.

#### Scenario: The redaction page offers the flag form
- **GIVEN** an authenticated `owner` session AND a chat message `<M>`
- **WHEN** `GET /admin/chat-messages/<M>` is served
- **THEN** the body SHALL contain a form posting to `/admin/moderation-queue/flag` with hidden `target_type` = `chat_message` and `target_id` = `<M>`, a `note` input and a non-empty `_csrf` hidden field

#### Scenario: The post-redaction fragment keeps a usable flag form
- **GIVEN** an authenticated `admin` session with a valid CSRF token AND an unredacted chat message `<M>`
- **WHEN** the admin redacts `<M>` with `HX-Request: true`
- **THEN** the returned panel fragment SHALL contain the flag form for `<M>` with a non-empty `_csrf` hidden field
