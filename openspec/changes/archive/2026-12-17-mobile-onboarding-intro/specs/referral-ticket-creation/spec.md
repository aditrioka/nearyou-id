## MODIFIED Requirements

### Requirement: Referral creation is best-effort, non-blocking, and silent

Referral ticket creation SHALL run only after the inviting `users` row is committed, in its own transaction, and MUST NOT alter the signup outcome. Any referral failure — missing/blank code, unresolvable code, failed inviter or invitee validation, burst-rate rejection, duplicate-invitee conflict, or an unexpected error in the referral path — MUST be swallowed: signup still returns HTTP `201` with the identical `{ access_token, refresh_token, expires_in, username }` body and MUST NOT introduce any new error code on the signup path. Every referral attempt (created OR rejected-with-reason) MUST be recorded via server-side structured logging only; the outcome MUST NOT be observable by the caller (anti-probing).

#### Scenario: Referral failure never fails signup
- **WHEN** any referral validation fails or the referral path throws
- **THEN** the signup response is HTTP `201` with the normal token-pair body AND no signup error code is emitted

#### Scenario: Outcome is indistinguishable to the caller
- **WHEN** two otherwise-identical signups are made — one whose code creates a ticket, one whose code is rejected
- **THEN** the two signup responses are byte-identical apart from the freshly issued token values and the generated `username` of each new account, which does not depend on the referral outcome

#### Scenario: Every attempt is audit-logged server-side
- **WHEN** a referral attempt is processed (whether a ticket is created or rejected)
- **THEN** a structured server-side log entry records the outcome and, on rejection, the reason — with no caller-visible signal
