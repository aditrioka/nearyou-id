## MODIFIED Requirements

### Requirement: `premium_reply_cap_override` Firebase Remote Config flag

The reply service SHALL read the Firebase Remote Config flag `premium_reply_cap_override` on every `POST /api/v1/posts/{post_id}/replies` request from a Free-tier caller (Premium calls skip the daily limiter entirely, so the flag is irrelevant for them). The value MAY come from the shared 30-second Redis cache of flag reads (docs/11 § 3.3), so a changed flag binds within 30 seconds.

When the flag is unset, malformed, ≤ 0, or unavailable due to Remote Config error: the daily cap is `20` (the canonical default). When the flag is set to a positive integer N: the daily cap is `N`. The flag MUST mirror the `premium_like_cap_override` Decision 28 contract from `like-rate-limit` byte-for-byte (default-fallback shape, request-time read, mid-day flip-binds-within-30-seconds behavior).

#### Scenario: Flag unset uses 20 default
- **WHEN** `premium_reply_cap_override` is unset in Remote Config AND Free caller A attempts a 21st reply in a day
- **THEN** the response is HTTP 429 (daily cap = 20)

#### Scenario: Flag = 30 raises the cap
- **WHEN** `premium_reply_cap_override = 30` AND Free caller A has 30 successful replies today AND attempts a 31st reply
- **THEN** the 30th reply (within the override) returned HTTP 201 AND the 31st returns HTTP 429 with `error.code = "rate_limited"`

#### Scenario: Flag = 5 lowers the cap mid-day
- **WHEN** Free caller A has 7 successful replies today (under the original 20 cap) AND `premium_reply_cap_override = 5` is set AND A attempts an 8th reply
- **THEN** the response is HTTP 429 (the override applies at request time; users above the new cap are rate-limited as soon as the new value is read)

#### Scenario: Flag = 0 falls back to default
- **WHEN** `premium_reply_cap_override = 0` (invalid) AND Free caller A attempts a 21st reply in a day
- **THEN** the response is HTTP 429 (the cap remains 20, not 0)

#### Scenario: Flag malformed (non-integer string) falls back to default
- **WHEN** `premium_reply_cap_override = "thirty"` (or any non-integer-parseable value returned by the Remote Config client) AND Free caller A attempts a 21st reply in a day
- **THEN** the response is HTTP 429 (the cap remains 20). The implementation MUST also slf4j-WARN-log the malformed value so ops can detect the misconfiguration, but the integration-test assertion is the response status only (logging behavior is implementation-tested via service-level unit tests, not via a `ListAppender` in the HTTP-level test class)

#### Scenario: Flag oversized integer (above any sane cap) falls back to default
- **WHEN** `premium_reply_cap_override = Long.MAX_VALUE` or any positive value above 10,000 (clearly absurd) AND Free caller A attempts a 21st reply
- **THEN** the response is HTTP 429 (the cap is clamped to default 20). The upper-bound clamp prevents accidental cap removal via a typo (e.g., `2000000000` instead of `20`). Implementations MAY pick any specific clamp threshold ≥ 1000 (no abuse signal supports a Free user posting >1000 replies/day). The implementation MUST also slf4j-WARN-log the clamped value, but the integration-test assertion is response status only (mirrors the malformed-flag scenario hedge).

#### Scenario: Remote Config network failure falls back to default
- **WHEN** the Remote Config SDK throws an `IOException` (or any error) when the reply handler attempts to read `premium_reply_cap_override` AND Free caller A attempts a 21st reply in a day
- **THEN** the response is HTTP 429 (the cap defaults to 20) AND the request does NOT 5xx — Remote Config errors MUST NOT propagate into a user-facing 5xx since the safe default is conservative (the canonical 20/day cap)

#### Scenario: Flag does NOT affect Premium
- **WHEN** `premium_reply_cap_override = 5` AND Premium caller A attempts an 8th reply
- **THEN** the response is HTTP 201 (Premium skips the daily limiter entirely)
