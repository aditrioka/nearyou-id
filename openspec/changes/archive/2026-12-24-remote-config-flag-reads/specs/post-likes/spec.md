## MODIFIED Requirements

### Requirement: `premium_like_cap_override` Firebase Remote Config flag

The like service SHALL read the Firebase Remote Config flag `premium_like_cap_override` on every `POST /api/v1/posts/{post_id}/like` request from a Free-tier caller (Premium calls skip the daily limiter entirely, so the flag is irrelevant for them). The value MAY come from the shared 30-second Redis cache of flag reads (docs/11 § 3.3), so a changed flag binds within 30 seconds.

When the flag is unset, malformed, ≤ 0, or unavailable due to Remote Config error: the daily cap is `10` (the canonical default). When the flag is set to a positive integer N: the daily cap is `N`. The flag MUST NOT affect the burst limit (500/hour stays fixed for both tiers per the previous requirement).

The flag is intended for ops-side adjustment per Decision 28 in [`docs/08-Roadmap-Risk.md`](../../../docs/08-Roadmap-Risk.md): tightening on anti-abuse signals or loosening on D7 retention impact, both without a mobile release.

#### Scenario: Flag unset uses 10 default
- **WHEN** `premium_like_cap_override` is unset in Remote Config AND Free caller A attempts an 11th like in a day
- **THEN** the response is HTTP 429 (daily cap = 10)

#### Scenario: Flag = 20 raises the cap
- **WHEN** `premium_like_cap_override = 20` AND Free caller A has 20 successful likes today AND attempts a 21st like
- **THEN** the 20th like (within the override) returned HTTP 204 AND the 21st returns HTTP 429 with `error.code = "rate_limited"`

#### Scenario: Flag = 5 lowers the cap mid-day
- **WHEN** Free caller A has 7 successful likes today (under the original 10 cap) AND `premium_like_cap_override = 5` is set AND A attempts an 8th like
- **THEN** the response is HTTP 429 (the override applies at request time; users above the new cap are rate-limited as soon as the new value is read)

#### Scenario: Flag = 0 falls back to default
- **WHEN** `premium_like_cap_override = 0` (invalid) AND Free caller A attempts an 11th like in a day
- **THEN** the response is HTTP 429 (the cap remains 10, not 0)

#### Scenario: Flag malformed (non-integer string) falls back to default
- **WHEN** `premium_like_cap_override = "twenty"` (or any non-integer-parseable value returned by the Remote Config client) AND Free caller A attempts an 11th like in a day
- **THEN** the response is HTTP 429 (the cap remains 10) AND a Sentry WARN is logged identifying the malformed value (so ops can detect the misconfiguration)

#### Scenario: Remote Config network failure falls back to default
- **WHEN** the Remote Config SDK throws an `IOException` (or any error) when the like handler attempts to read `premium_like_cap_override` AND Free caller A attempts an 11th like in a day
- **THEN** the response is HTTP 429 (the cap defaults to 10) AND the request does NOT 5xx — Remote Config errors MUST NOT propagate into a user-facing 5xx since the safe default is conservative (the canonical 10/day cap)

#### Scenario: Flag does NOT affect Premium
- **WHEN** `premium_like_cap_override = 5` AND Premium caller A attempts an 8th like
- **THEN** the response is HTTP 204 (Premium skips the daily limiter entirely)

#### Scenario: Flag does NOT affect burst limit
- **WHEN** `premium_like_cap_override = 50` AND Free caller A has 50 successful likes today (newly within the override) AND has 500 likes in the last hour
- **THEN** the next like returns HTTP 429 from the burst limiter (the burst cap is unchanged at 500)
