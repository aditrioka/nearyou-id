## MODIFIED Requirements

### Requirement: Dual-mode HTMX / no-JS response

A successful redaction SHALL re-render the redaction page fragment (with the message now shown as the redacted placeholder) for an `HX-Request`, or 303-redirect back to `GET /admin/chat-messages/{id}` for the no-JS path. No-op and rate-limit outcomes SHALL re-render with an in-band informational message (fragment for HTMX, full page for no-JS). When the message no longer exists there is no page to re-render: the response SHALL be `404` with a plain-text reason, which an HTMX request shows in the panel's error area (`admin-panel-scaffold`). This mirrors the shipped report-resolution dual-mode response.

#### Scenario: HTMX success swaps the redacted fragment
- **GIVEN** an `HX-Request` redaction POST that applies
- **THEN** the response is HTTP 200 with the page fragment showing `<M>` as redacted

#### Scenario: No-JS success redirects
- **GIVEN** a non-HX redaction POST that applies
- **THEN** the response is HTTP 303 with `Location: /admin/chat-messages/<M>`

#### Scenario: The message no longer exists
- **GIVEN** a redaction page whose message was deleted after the page loaded
- **WHEN** the redaction is posted
- **THEN** the response is HTTP 404 with a `text/plain` reason AND no `admin_actions_log` row is written
