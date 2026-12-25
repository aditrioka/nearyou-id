## MODIFIED Requirements

### Requirement: A pending deletion shows a non-blocking restore banner

When the account has a pending deletion (`GET /api/v1/account/deletion-request` reports a scheduled hard-delete), `SettingsScreen` SHALL show a **non-blocking** banner stating the account is scheduled for deletion and the restore-by date (`scheduled_hard_delete_at`, formatted via `:shared:resources`), with a "Batalkan" action that issues `DELETE /api/v1/account/deletion-request` to restore. The account is otherwise fully functional during grace (the deletion request is NOT a suspension — see `account-deletion`). A successful cancel SHALL clear the banner; a failed cancel SHALL keep the banner and surface a non-trapping error (no optimistic clear).

The banner is the first thing on the screen and "Hapus akun" the last row. When the user confirms a deletion on this screen and the server schedules it, the screen SHALL therefore scroll to the banner, once. A deletion that was already pending when the screen opened SHALL NOT move the list.

#### Scenario: Pending deletion renders the restore banner with the deadline
- **GIVEN** a MockEngine returning `GET /api/v1/account/deletion-request` → a pending schedule with a `scheduled_hard_delete_at`
- **WHEN** `SettingsScreen` is rendered
- **THEN** a non-blocking banner is shown referencing the restore-by date AND a "Batalkan" action is present

#### Scenario: Batalkan restores the account and clears the banner
- **GIVEN** the restore banner shown and a MockEngine recording requests
- **WHEN** "Batalkan" is activated and the server responds success
- **THEN** exactly one `DELETE /api/v1/account/deletion-request` was recorded AND the banner is cleared

#### Scenario: A failed cancel keeps the banner
- **GIVEN** the restore banner shown and a MockEngine returning `DELETE /api/v1/account/deletion-request` → `500`
- **WHEN** "Batalkan" is activated
- **THEN** the banner remains AND a non-trapping error is surfaced (no optimistic clear, no crash)

#### Scenario: No pending deletion renders no banner
- **GIVEN** a MockEngine returning `GET /api/v1/account/deletion-request` → no pending schedule
- **WHEN** `SettingsScreen` is rendered
- **THEN** no scheduled-deletion banner is shown

#### Scenario: Confirming a deletion brings the banner into view
- **GIVEN** `SettingsScreen` scrolled down to "Hapus akun"
- **WHEN** the user confirms the deletion and the server responds with a schedule
- **THEN** the restore banner is within the visible part of the screen AND the list can be scrolled down again afterwards
