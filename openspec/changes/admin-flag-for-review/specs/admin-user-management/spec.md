## ADDED Requirements

### Requirement: The profile page renders a flag-for-review control

The profile page SHALL render a "Flag for review" control in its Actions card when the `{id}` resolves to a user. The control SHALL be a plain POST form to `/admin/moderation-queue/flag` (capability `admin-moderation-queue`) carrying hidden `target_type=user` and `target_id=<id>`, a required `note` input limited to 500 characters, and the session CSRF token as a `_csrf` hidden field. It SHALL be rendered for every admin role, like the page's other action controls; the flag route's role gate enforces the tier. Serving the page SHALL still write nothing. A `moderation_queue_flagged` audit row naming the user in `after_state.user_id` SHALL appear in the page's history timeline through the existing `after_state` arm.

#### Scenario: The profile page offers the flag control
- **GIVEN** an authenticated admin session AND a user `<id>`
- **WHEN** `GET /admin/users/<id>` is served
- **THEN** the body SHALL contain a form posting to `/admin/moderation-queue/flag` with hidden `target_type` = `user` and `target_id` = `<id>`, a `note` input and a `_csrf` hidden field

#### Scenario: An unknown user renders no flag control
- **GIVEN** an authenticated admin session AND a well-formed UUID matching no user
- **WHEN** `GET /admin/users/<uuid>` is served
- **THEN** the body SHALL render the inline empty state AND SHALL NOT contain a form posting to `/admin/moderation-queue/flag`
