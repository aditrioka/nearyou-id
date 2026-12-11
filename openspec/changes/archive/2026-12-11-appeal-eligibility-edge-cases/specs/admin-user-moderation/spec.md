## ADDED Requirements

### Requirement: Lifting a CSAM-origin ban by manual unban is restricted to the owner

`POST /admin/users/{id}/unban` SHALL require `role = 'owner'` when the target is `is_banned = TRUE` with `users.ban_origin = 'csam'`. The `owner`/`admin` tier for permanent bans does not apply to these bans. The rule closes the path around `admin-appeal-review`'s owner-only approval of CSAM-origin appeals: an `admin` cannot lift the same ban by manual unban.

The check SHALL run inside the unban transaction, after reading the target's locked state, like the existing moderator/permanent-ban check. A rejection SHALL respond HTTP 403 with a message naming the owner requirement, and write no state change and no `user_unbanned` audit row.

#### Scenario: An admin cannot unban a CSAM-origin ban
- **GIVEN** an authenticated session for an admin whose `role = 'admin'` (with a valid CSRF token)
- **AND** a target user with `is_banned = TRUE`, `suspended_until IS NULL`, `ban_origin = 'csam'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the response status SHALL be 403
- **AND** the target SHALL remain `is_banned = TRUE` AND no `user_unbanned` audit row SHALL be written

#### Scenario: The owner can unban a CSAM-origin ban
- **GIVEN** an authenticated session for an admin whose `role = 'owner'` (with a valid CSRF token) AND a target user with `ban_origin = 'csam'` and `is_banned = TRUE`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target SHALL have `is_banned = FALSE`, `suspended_until = NULL`

#### Scenario: An admin can still unban an admin-origin permanent ban
- **GIVEN** an authenticated session for an admin whose `role = 'admin'` AND a permanently-banned target with `ban_origin = 'admin'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target SHALL have `is_banned = FALSE`

## MODIFIED Requirements

### Requirement: State-changing actions are role-gated; lifting a permanent ban is restricted to owner/admin

The system SHALL restrict `POST /admin/users/{id}/suspend` and `POST /admin/users/{id}/unban` to admins whose `admin_users.role` is `owner`, `admin`, or `moderator`. A `read_only` admin SHALL be rejected with HTTP 403 (authenticated but unauthorized — NOT a redirect) on either route, with no state change and no audit row. This base role check SHALL run AFTER CSRF validation. ADDITIONALLY, because lifting a PERMANENT ban (`is_banned = TRUE AND suspended_until IS NULL`) is a higher-trust, harder-to-undo action than a 7-day suspension or lifting a time-bound suspension, the unban handler SHALL require `role` ∈ {`owner`, `admin`} when the target is permanently banned — a `moderator` attempting to unban a permanently-banned target SHALL be rejected with HTTP 403, with no state change and no audit row. The permanent-ban role check SHALL occur after reading the target's current state within the same transaction, so the moderator rejection writes nothing. A permanent ban whose `users.ban_origin = 'csam'` is further restricted to `owner` (see "Lifting a CSAM-origin ban by manual unban is restricted to the owner"); the `owner`/`admin` tier below applies to every other permanent ban. (Contrast: `admin-actions-log-viewer` reads are available to ALL roles including `read_only`; this is the first role-gated admin WRITE, and the permanent-ban tier mirrors the higher-trust gate that chat redaction places at `owner`/`admin`.)

#### Scenario: read_only admin is forbidden from suspending

- **GIVEN** an authenticated session for an admin whose `role = 'read_only'` (with a valid CSRF token)
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the response status SHALL be 403
- **AND** the target user's `is_banned` / `suspended_until` SHALL be unchanged
- **AND** no `user_suspended` `admin_actions_log` row SHALL be written

#### Scenario: read_only admin is forbidden from unbanning

- **GIVEN** an authenticated session for an admin whose `role = 'read_only'` (with a valid CSRF token) AND a banned target user
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL remain banned AND no `user_unbanned` audit row SHALL be written

#### Scenario: moderator admin is permitted to suspend

- **GIVEN** an authenticated session for an admin whose `role = 'moderator'` (with a valid CSRF token) AND an eligible target user
- **WHEN** the client sends `POST /admin/users/{id}/suspend`
- **THEN** the request SHALL be authorized (not 403) AND the target user SHALL be suspended per the suspend requirement

#### Scenario: moderator admin is permitted to unban a time-bound suspension

- **GIVEN** an authenticated session for an admin whose `role = 'moderator'` (with a valid CSRF token) AND a target user with `is_banned = TRUE`, `suspended_until = NOW() + INTERVAL '4 days'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target user SHALL have `is_banned = FALSE`, `suspended_until = NULL`

#### Scenario: moderator admin is forbidden from unbanning a permanent ban

- **GIVEN** an authenticated session for an admin whose `role = 'moderator'` (with a valid CSRF token) AND a target user with `is_banned = TRUE`, `suspended_until IS NULL` (permanent ban)
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the response status SHALL be 403
- **AND** the target user SHALL remain `is_banned = TRUE`, `suspended_until IS NULL` AND no `user_unbanned` audit row SHALL be written

#### Scenario: admin role is permitted to unban a permanent ban

- **GIVEN** an authenticated session for an admin whose `role = 'admin'` (with a valid CSRF token) AND a permanently-banned target user whose `ban_origin` is not `'csam'`
- **WHEN** the client sends `POST /admin/users/{id}/unban`
- **THEN** the request SHALL be authorized AND the target user SHALL have `is_banned = FALSE`, `suspended_until = NULL`
