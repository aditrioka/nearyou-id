## MODIFIED Requirements

### Requirement: An effectively-private author's list is follower-gated

When the resolved other-user target is **effectively private** and the caller has no `follows` edge to the target, the endpoint SHALL respond `403` with `{"error":{"code":"profile_private"}}` and no posts.

- **Effectively private** uses the canonical formula in `private-profile` § When an account is effectively private, through the shared SQL fragment. A deleted target never reaches this check: it answers `404`.
- A caller who follows the target SHALL get the normal `200` list.
- A Free target with a stale opt-in (and no grace) is not effectively private, so the list is returned.

#### Scenario: A non-follower of a private author is refused
- **GIVEN** T has `private_profile_opt_in = TRUE` AND `subscription_status = 'premium_active'`, and V does not follow T
- **WHEN** V calls `GET /api/v1/users/{T}/posts`
- **THEN** the response is `403` with code `profile_private` AND the body carries no posts

#### Scenario: A follower of a private author gets the list
- **GIVEN** the same private T, and V follows T
- **WHEN** V lists T's posts
- **THEN** the response is `200` with T's visible posts

#### Scenario: The grace window keeps the gate; a stale Free opt-in does not
- **WHEN** T is Free with a future `privacy_flip_scheduled_at`, and separately T is Free with `private_profile_opt_in = TRUE` and no grace, and a non-follower V lists T's posts each time
- **THEN** the first is `403 profile_private` AND the second is `200`
