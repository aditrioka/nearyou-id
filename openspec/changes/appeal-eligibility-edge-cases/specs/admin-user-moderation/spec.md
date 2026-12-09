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
