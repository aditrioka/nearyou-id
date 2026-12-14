## ADDED Requirements

### Requirement: The edit-history page renders a flag-for-review form that posts elsewhere

When the post exists, the edit-history page SHALL render a "Flag for review" plain POST form to `/admin/moderation-queue/flag` (capability `admin-moderation-queue`). The form SHALL carry hidden `target_type=post` and `target_id=<post_id>`, a required `note` input limited to 500 characters, and the session CSRF token as a `_csrf` hidden field. The page SHALL still perform no in-place mutation: its existing read-only requirement is unchanged, its single control POSTs to the flag endpoint, and serving the page writes nothing. The page's info banner SHALL name both the Report Queue and the Moderation Queue as where content actions happen. When the post does not exist, the empty state SHALL render no flag form.

#### Scenario: An existing post offers the flag form
- **GIVEN** an authenticated admin session AND a post `<P>`
- **WHEN** `GET /admin/posts/<P>/edits` is served
- **THEN** the body SHALL contain a form posting to `/admin/moderation-queue/flag` with hidden `target_type` = `post` and `target_id` = `<P>`, a `note` input and a `_csrf` hidden field

#### Scenario: The banner names both queues
- **GIVEN** an authenticated admin session AND a post `<P>`
- **WHEN** `GET /admin/posts/<P>/edits` is served
- **THEN** the info banner SHALL name both the Report Queue and the Moderation Queue

#### Scenario: The empty state offers no flag form
- **GIVEN** an authenticated admin session AND a well-formed UUID matching no post
- **WHEN** `GET /admin/posts/<uuid>/edits` is served
- **THEN** the body SHALL NOT contain a form posting to `/admin/moderation-queue/flag`
