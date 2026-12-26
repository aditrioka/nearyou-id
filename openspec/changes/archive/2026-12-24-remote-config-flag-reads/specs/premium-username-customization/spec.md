## MODIFIED Requirements

### Requirement: Feature-flag kill switch

The system SHALL gate both username endpoints behind the `premium_username_customization_enabled` Remote Config flag (default TRUE), checked BEFORE the Premium gate. When the flag is FALSE, the capability SHALL behave as if unavailable. While Remote Config cannot be read, a switched-off capability SHALL stay off (`remote-config-flag-reads`).

#### Scenario: Flag OFF disables the change endpoint
- **WHEN** `premium_username_customization_enabled` is FALSE and a Premium user calls `PATCH /api/v1/user/username`
- **THEN** the system SHALL respond `503` and SHALL NOT change the username

#### Scenario: Flag OFF disables the availability probe
- **WHEN** `premium_username_customization_enabled` is FALSE and a Premium user calls `GET /api/v1/username/check`
- **THEN** the system SHALL respond `503`

#### Scenario: The capability stays off while Remote Config gives no answer
- **WHEN** the last value read from Remote Config is FALSE, the cached value has expired, Remote Config cannot be read, and a Premium user calls either endpoint
- **THEN** the system SHALL respond `503`
