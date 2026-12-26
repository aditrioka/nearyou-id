# remote-config-flag-reads Specification

## Purpose

The `remote-config-flag-reads` capability defines how the backend reads Firebase Remote Config flags on request paths. Reads go through a 30-second Redis cache, so the number of requests to Google does not grow with traffic and a changed flag takes effect within 30 seconds. A feature that was switched off stays off while Remote Config cannot be read; every other flag then uses its documented default. What a flag controls, and its default, belongs to the capability that reads it.
## Requirements
### Requirement: Flag reads on request paths go through a 30-second Redis cache

Every flag that a request path reads through the backend's `RemoteConfig` port SHALL be served from Redis for 30 seconds under `{scope:remote_config}:{flag:<name>}`. The first read after that asks Google. An unset flag and a failed read SHALL be cached for the same time, so neither sends a request to Google on every call. A value changed in the admin panel or in Firebase SHALL therefore take effect within 30 seconds while Google answers, without a deploy.

`ImageUploadFlagGate` and `AdsEnabledFlagGate` use the same key, so their 30 seconds and this cache's never add up. The Layer 3 and word-list loaders keep their own 5-minute caches.

#### Scenario: Repeated reads reach Google once per 30 seconds
- **WHEN** the same flag is read several times within 30 seconds
- **THEN** Google receives one request AND every read returns the same value

#### Scenario: A changed flag takes effect within 30 seconds
- **GIVEN** `search_enabled` was read as `false`
- **WHEN** it is set to `true` AND 30 seconds have passed since that read
- **THEN** the next read returns `true`

#### Scenario: An unset or unreadable flag is cached too
- **WHEN** a flag that is not set, or that Google does not answer for, is read three times within 30 seconds
- **THEN** each read returns "no value", so the call site uses its default, AND Google receives one request

### Requirement: A switched-off feature stays off while Remote Config cannot be read

When Remote Config cannot be read, a boolean flag whose last value read was `false` SHALL still be read as `false`. The rule SHALL apply to every reader, whatever the default of the flag. Every other flag SHALL then fall to its documented default: a flag that defaults to off closes, a cap override uses its standard cap.

The memory SHALL be replaced by every answer from Google, including the answer that the flag is not set. It is kept in Redis for 30 days after the last answer, and in the process that received the answer. When neither is available, the documented default applies.

#### Scenario: A switched-off search does not switch itself on
- **GIVEN** `search_enabled` was last read as `false` AND the cached value has expired
- **WHEN** Google does not answer
- **THEN** the flag is still read as `false`, for as long as Google does not answer

#### Scenario: The feature comes back when Google answers
- **GIVEN** a flag that is kept off by this rule
- **WHEN** Google answers with `true`, or answers that the flag is not set
- **THEN** the next read uses that answer

#### Scenario: A flag that fails closed still closes
- **GIVEN** `image_upload_enabled` was last read as `true` AND the cached value has expired
- **WHEN** Google does not answer
- **THEN** the effective value is `false`

#### Scenario: Redis is unavailable too
- **GIVEN** a running process that last read `search_enabled` as `false`
- **WHEN** neither Google nor Redis answers
- **THEN** that process still reads the flag as `false`

#### Scenario: Nothing is known about the flag
- **WHEN** Google does not answer for a flag that was never read before
- **THEN** the documented default of the flag applies

