## RENAMED Requirements

- FROM: `### Requirement: private_profile_opt_in is effective only while the user is Premium (canonical formula, unchanged)`
- TO: `### Requirement: When an account is effectively private (canonical formula)`

## MODIFIED Requirements

### Requirement: When an account is effectively private (canonical formula)

A user's private-profile preference SHALL be **effective** if and only if `private_profile_opt_in = TRUE AND subscription_status IN ('premium_active','premium_billing_retry')`, OR the 72h privacy-flip grace short-circuit applies (`privacy_flip_scheduled_at IS NOT NULL AND privacy_flip_scheduled_at > now()`). This is the canonical effective-private formula (`docs/05-Implementation.md` § Effective private).

**A deleted account needs no subscription.** Once the account is deleted (`deleted_at IS NOT NULL`), `private_profile_opt_in = TRUE` alone SHALL make it effectively private. The deletion records in that column whether the account was effectively private at that moment (`account-hard-delete-worker`). No subscription event, timer, admin action or settings write SHALL change it afterwards.

- **Where it is implemented:** in `JdbcUserProfileReader` (the self `is_private` projection) and in every private read gate: the `premium-search` Premium private-profile gate, the profile post lists, header location and liked list (`profile-post-lists`, `user-profile-read`), the guest feed (`guest-global-feed`), and the signed-in Nearby and Global timelines (`nearby-timeline`, `global-timeline`).
- **Shared fragment:** the gates SHALL share one SQL fragment for the formula, so a gate cannot drift from it, as the search gate once did by dropping the grace term.
- **Scope of this capability:** it adds the user-facing writer that sets the opt-in. That write SHALL leave a deleted account's row unchanged.

**The window is held while a deletion is pending.** While the account has a pending deletion request, the 72-hour window SHALL NOT run out before the deletion does: its deadline is moved to 30 days after the planned deletion (`account-deletion`).

A live Free user with a stale `private_profile_opt_in = TRUE` is treated as NOT effectively private.

#### Scenario: Premium-active user with the opt-in is effective
- **WHEN** a user has `private_profile_opt_in = TRUE` AND `subscription_status = 'premium_active'`
- **THEN** the user's private-profile preference is effective

#### Scenario: Free user with a stale opt-in is not effective
- **WHEN** a user has `private_profile_opt_in = TRUE` AND `subscription_status = 'free'` AND no future `privacy_flip_scheduled_at`
- **THEN** the user's private-profile preference is NOT effective

#### Scenario: The existing search gate is the read enforcement (unchanged)
- **WHEN** an effectively-private Premium author A's posts are searched by a viewer V who does NOT follow A
- **THEN** A's posts are excluded from V's search results (the shipped `premium-search` Premium private-profile gate). The other read gates are listed in § "Private-profile read-hiding is limited to the listed gates"

#### Scenario: Every gate honours the grace window
- **GIVEN** a Free author A whose `privacy_flip_scheduled_at` is in the future, a post P by A that viewer V liked, and V does not follow A
- **WHEN** V searches for P, lists A's profile posts, reads A's profile, lists V's own liked posts, and reads Nearby and Global
- **THEN** the search excludes P, the profile list answers `403 profile_private`, the profile read omits `locationCity`, AND the liked list, Nearby and Global exclude P

#### Scenario: A deleted account stays private without a subscription
- **GIVEN** a deleted account with `private_profile_opt_in = TRUE`, `subscription_status = 'free'` and no future `privacy_flip_scheduled_at`
- **WHEN** Nearby, Global or a viewer's liked list would include one of its posts
- **THEN** the account is effectively private AND the post is not listed

#### Scenario: A settings write that races the deletion changes nothing
- **GIVEN** an account that was effectively private when it was deleted
- **WHEN** an opt-out or opt-in write for that account reaches the database after the deletion
- **THEN** its `users` row is unchanged

#### Scenario: Only the known writers touch the opt-in
- **WHEN** the backend sources are scanned for writes to `private_profile_opt_in`
- **THEN** exactly the settings writer, the privacy-flip worker, the admin resolve and the hard-delete worker are found
