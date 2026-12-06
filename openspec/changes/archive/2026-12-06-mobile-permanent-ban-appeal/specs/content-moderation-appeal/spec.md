## MODIFIED Requirements

### Requirement: Own-appeal-status read

The backend SHALL expose an authenticated read (under the ban-exempt realm) returning the caller's most-recent appeal `status` (`pending` / `approved` / `rejected`), `action_type`, `created_at`, `reviewed_at`, and `decision_reason` when present. When the caller has never submitted an appeal, the endpoint MUST return an empty/no-appeal result rather than an error.

The read MUST scope to the caller's CURRENT moderation action. While the caller is `is_banned`, a decided appeal that provably belongs to an EARLIER action MUST be treated as no appeal (the empty/no-appeal result), so a re-banned user reaches the submission form instead of a stale read-only decision. Two cases are provably earlier: an `approved` appeal (an approval lifts the ban, so any live ban is a newer action), and a `rejected` appeal whose `action_type` differs from the live action's server-derived `action_type` (an escalation, e.g. a suspension escalated to a permanent ban). A `pending` appeal is always returned. A caller who is not banned always reads their most-recent appeal, so an appellant whose ban an approval lifted still reads the `approved` decision with a normal access token.

#### Scenario: Pending appeal status returned
- **GIVEN** caller A has a `pending` appeal
- **WHEN** A reads their appeal status
- **THEN** the response reports `status = 'pending'` with the submission `created_at`

#### Scenario: Decided appeal status with reason returned
- **GIVEN** caller A's latest appeal is `rejected` with a `decision_reason`
- **WHEN** A reads their appeal status
- **THEN** the response reports `status = 'rejected'`, the `decision_reason`, and `reviewed_at`

#### Scenario: No appeal yet returns a no-appeal result
- **GIVEN** caller E has never submitted an appeal
- **WHEN** E reads their appeal status
- **THEN** the response is a successful empty/no-appeal result (not a 4xx error)

#### Scenario: An approved appeal from an earlier ban is not returned to a re-banned caller
- **GIVEN** caller F's latest appeal is `approved` and F is banned again (`is_banned = TRUE`), with the same action type as the approved appeal
- **WHEN** F reads their appeal status
- **THEN** the response is the empty/no-appeal result
- **AND** F can submit a new appeal for the live action

#### Scenario: A rejected suspension appeal is not returned after an escalation to a permanent ban
- **GIVEN** caller G's latest appeal is a `rejected` appeal with `action_type = 'suspension'`
- **AND** G is now permanently banned (`is_banned = TRUE`, `suspended_until IS NULL`)
- **WHEN** G reads their appeal status
- **THEN** the response is the empty/no-appeal result

#### Scenario: A pending appeal is returned even when the live action changed
- **GIVEN** caller J has a `pending` appeal with `action_type = 'suspension'`
- **AND** J is now permanently banned
- **WHEN** J reads their appeal status
- **THEN** the response reports `status = 'pending'` and `action_type = 'suspension'`

#### Scenario: A rejected appeal for the same live action type is still returned
- **GIVEN** caller H is permanently banned and H's latest appeal is a `rejected` appeal with `action_type = 'permanent_ban'`
- **WHEN** H reads their appeal status
- **THEN** the response reports `status = 'rejected'` and `action_type = 'permanent_ban'`
