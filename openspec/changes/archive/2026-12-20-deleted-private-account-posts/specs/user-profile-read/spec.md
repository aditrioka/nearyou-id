## MODIFIED Requirements

### Requirement: Privacy state is self-only

`isPrivate` MUST be populated only when `isSelf = true`. For any other-user read it MUST be `null`. When `isSelf = true`, `isPrivate` MUST be the canonical "effectively private" value that `private-profile` § When an account is effectively private defines, read through the shared SQL fragment.

A Free user with a stale `private_profile_opt_in = TRUE` and no running 72-hour window therefore reads `isPrivate = false`, because the private profile is a Premium feature. The value is `true` inside the window.

#### Scenario: Privacy flag requires the premium-status conjunct
- **WHEN** a self-reading viewer has `private_profile_opt_in = TRUE` AND `subscription_status = 'premium_active'` (and no grace scheduled)
- **THEN** `isPrivate = true`
- **WHEN** a self-reading viewer has `private_profile_opt_in = TRUE` but `subscription_status = 'free'` (and no grace scheduled)
- **THEN** `isPrivate = false` (the stale opt-in does not make a Free user effectively private)

#### Scenario: Privacy flag honors the grace short-circuit
- **WHEN** a self-reading viewer whose effective-private base term is false (e.g. `subscription_status = 'free'`) is within the 72h grace (`privacy_flip_scheduled_at` is in the future)
- **THEN** `isPrivate = true`
- **WHEN** the grace has elapsed (`privacy_flip_scheduled_at` is in the PAST) and the base term is false
- **THEN** `isPrivate = false`

#### Scenario: Privacy flag is self-only
- **WHEN** a viewer V reads another user T (T != V), regardless of T's `private_profile_opt_in`
- **THEN** `isPrivate` is `null`
