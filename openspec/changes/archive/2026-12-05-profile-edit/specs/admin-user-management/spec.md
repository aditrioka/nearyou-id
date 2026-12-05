## MODIFIED Requirements

### Requirement: The profile block renders the user's identity and current moderation state

The profile block SHALL display the target user's `id` (UUID), `username`, `display_name`, `bio` (the user-written profile text, set via `profile-edit`; an em dash when `NULL`, line breaks preserved), `is_premium`, `created_at` (account age), and `private_profile_opt_in`, together with the current moderation state `is_banned`, `suspended_until`, and `is_shadow_banned`. Every rendered value SHALL pass through Pebble autoescape (no `| raw`).

#### Scenario: Identity and moderation state are rendered

- **GIVEN** an authenticated session AND a user with `is_banned = TRUE`, `suspended_until = <a future instant>`, `is_premium = TRUE`
- **WHEN** the client sends `GET /admin/users/<that-uuid>`
- **THEN** the rendered body SHALL display that user's `username` and `display_name` AND its `is_banned` / `suspended_until` / `is_shadow_banned` state AND its `is_premium` status

#### Scenario: A username containing markup is HTML-escaped

- **GIVEN** an authenticated session AND a user whose `display_name` contains `<script>alert(1)</script>`
- **WHEN** the profile page is served
- **THEN** the rendered body SHALL contain the escaped form (no executable `<script>` element from the `display_name` value)

#### Scenario: The bio is rendered escaped, and a missing bio shows a placeholder

- **GIVEN** an authenticated session AND a user whose `bio` is `Suka <b>kopi</b>`, and another user whose `bio` is `NULL`
- **WHEN** each profile page is served
- **THEN** the first body contains the escaped `Suka &lt;b&gt;kopi&lt;/b&gt;` in the Profile card AND the second shows the placeholder in the Bio row
