## MODIFIED Requirements

### Requirement: `premium_chat_send_cap_override` Firebase Remote Config flag

The chat send service SHALL read the Firebase Remote Config flag `premium_chat_send_cap_override` on every `POST /api/v1/chat/{conversation_id}/messages` request from a Free-tier caller (Premium calls skip the daily limiter entirely, so the flag is irrelevant for them). The value MAY come from the shared 30-second Redis cache of flag reads (docs/11 § 3.3), so a changed flag binds within 30 seconds.

When the flag is unset, malformed, ≤ 0, or unavailable due to Remote Config error: the daily cap is `50` (the canonical default). When the flag is set to a positive integer N: the daily cap is `N`. When the flag is set to a value above 10,000 (clearly absurd / typo): the cap falls back to the default `50` (anti-typo guard, mirrors the like and reply override fallbacks — 10,000 is the threshold that triggers the fallback, not a clamp value applied to the override). The flag MUST mirror the `premium_like_cap_override` and `premium_reply_cap_override` Decision 28 contract from `like-rate-limit` and `reply-rate-limit` byte-for-byte (default-fallback shape, request-time read, mid-day flip-binds-within-30-seconds behavior).

#### Scenario: Flag unset uses 50 default
- **WHEN** `premium_chat_send_cap_override` is unset in Remote Config AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (daily cap = 50)

#### Scenario: Flag = 60 raises the cap
- **WHEN** `premium_chat_send_cap_override = 60` AND Free caller A has 60 successful chat sends today AND attempts a 61st chat send
- **THEN** the 60th chat send (within the override) returned HTTP 201 AND the 61st returns HTTP 429 with `error.code = "rate_limited"`

#### Scenario: Flag = 10 lowers the cap mid-day
- **WHEN** Free caller A has 15 successful chat sends today (under the original 50 cap) AND `premium_chat_send_cap_override = 10` is set AND A attempts a 16th chat send
- **THEN** the response is HTTP 429 (the override applies at request time; users above the new cap are rate-limited as soon as the new value is read)

#### Scenario: Flag = 0 falls back to default
- **WHEN** `premium_chat_send_cap_override = 0` (invalid) AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the cap remains 50, not 0)

#### Scenario: Flag malformed (non-integer string) falls back to default
- **WHEN** `premium_chat_send_cap_override = "fifty"` (or any non-integer-parseable value returned by the Remote Config client) AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the cap remains 50). The implementation MUST also slf4j-WARN-log the malformed value so ops can detect the misconfiguration, but the integration-test assertion is the response status only (logging behavior is implementation-tested via service-level unit tests, not via a `ListAppender` in the HTTP-level test class)

#### Scenario: Flag oversized integer (above any sane cap) falls back to default
- **WHEN** `premium_chat_send_cap_override = Long.MAX_VALUE` or any positive value above 10,000 (clearly absurd) AND Free caller A attempts a 51st chat send
- **THEN** the response is HTTP 429 (the cap falls back to default 50). The upper-bound fallback prevents accidental cap removal via a typo (e.g., `5000000000` instead of `50`). Implementations MAY pick any specific threshold ≥ 10,000 (no abuse signal supports a Free user sending >10,000 chat messages/day). The implementation MUST also slf4j-WARN-log the oversized value, but the integration-test assertion is response status only (mirrors the malformed-flag scenario hedge).

#### Scenario: Remote Config network failure falls back to default
- **WHEN** the Remote Config SDK throws an `IOException` (or any error) when the chat send handler attempts to read `premium_chat_send_cap_override` AND Free caller A attempts a 51st chat send in a day
- **THEN** the response is HTTP 429 (the cap defaults to 50) AND the request does NOT 5xx — Remote Config errors MUST NOT propagate into a user-facing 5xx since the safe default is conservative (the canonical 50/day cap)

#### Scenario: Flag does NOT affect Premium
- **WHEN** `premium_chat_send_cap_override = 10` AND Premium caller A attempts a 16th chat send
- **THEN** the response is HTTP 201 (Premium skips the daily limiter entirely)
