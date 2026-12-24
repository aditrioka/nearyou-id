## MODIFIED Requirements

### Requirement: `ModerationMatchThresholdLoader` resolves the threshold via the same Remote Config + fallback path

A separate loader OR a sibling method on `ModerationListLoader` SHALL resolve the integer `moderation_match_threshold` from Firebase Remote Config (default value 3 when Remote Config is unreachable or returns a non-positive integer or returns a non-integer string). The 5-min Redis cache and Sentry-on-fallback contract apply equally; the cache key SHALL be `{scope:mod_list}:{tier:threshold}` (the `mod_list` scope namespace is reused across `tier:profanity` / `tier:uu_ite` / `tier:threshold` for cluster-safe `MGET`/`MULTI` operations on the same Redis hash slot — the threshold is treated as another moderation parameter colocated with the lists; the alternative `{scope:moderation}` scope was considered but `mod_list` keeps continuity with the lists' shape).

The threshold loader SHALL clamp the resolved value to `[1, 10000]`; values outside that range fall back to the default 3 (mirrors the oversized-flag clamp in `like-rate-limit` / `reply-rate-limit` precedents). The clamp SHALL apply on EVERY read, including Tier 1 (Redis cache) reads — a stale cached value from a prior bad Remote Config push (e.g., `0` or `999999`) MUST NOT propagate to the matcher. When the loader resolves to the default 3, it SHALL cache that default for the same 5 minutes, never the rejected value, so an unset, invalid or unreadable threshold does not reach Google for every moderated text. The default 3 aligns with Pre-Phase 1 §36 (`moderation_match_threshold` numeric parameter, default 3).

#### Scenario: Threshold default 3 when Remote Config unreachable
- **GIVEN** Redis cache miss for `{scope:mod_list}:{tier:threshold}` AND Firebase Remote Config returns a network error
- **WHEN** `loader.loadThreshold()` is invoked AND no repo fallback for the threshold exists
- **THEN** the result equals `3` AND a Sentry WARN with `tier = "remote_config"`, `to = "default_3"` is emitted

#### Scenario: Threshold clamped on out-of-range value
- **GIVEN** Firebase Remote Config returns `moderation_match_threshold = 0` (out of `[1, 10000]`)
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `3` (default; out-of-range value is treated as failure) AND a Sentry WARN with `reason = "out_of_range"` is emitted

#### Scenario: The default is cached, the rejected value is not
- **GIVEN** Redis cache miss AND `moderation_match_threshold` is not set, or is out of range
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the key `{scope:mod_list}:{tier:threshold}` holds `3`

#### Scenario: Threshold honored when within range
- **GIVEN** Firebase Remote Config returns `moderation_match_threshold = 5`
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `5` (no clamp, no fallback)

#### Scenario: Threshold clamped on cached out-of-range value (cached-0 poisoning prevention)
- **GIVEN** Redis key `{scope:mod_list}:{tier:threshold}` holds the value `"0"` (a stale cached value from a prior bad Remote Config push that has since been corrected, but the cache TTL has not yet elapsed)
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `3` (the default; the Tier 1 cache hit's `0` value is rejected by the same `[1, 10000]` clamp that applies to Tier 2 reads — a single bad Remote Config push CANNOT poison Layer 2 enforcement for the 5-min cache window)

#### Scenario: Threshold falls back to default on non-integer Remote Config value
- **GIVEN** Redis cache miss AND Firebase Remote Config returns `moderation_match_threshold = "abc"` (non-numeric string)
- **WHEN** `loader.loadThreshold()` is invoked
- **THEN** the result equals `3` (the default; the `RemoteConfigClient.fetchInt(...)` returns `null` for non-integer values, cascading to the next tier; if no further tier resolves, the default 3 is used) AND a Sentry WARN with `reason = "parse"` is emitted
