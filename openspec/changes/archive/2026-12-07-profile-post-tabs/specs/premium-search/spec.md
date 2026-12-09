## MODIFIED Requirements

### Requirement: Canonical FTS query reads visible_posts joined with visible_users

The repository SHALL execute the canonical query from `docs/05-Implementation.md` § Search Implementation (PostgreSQL FTS + pg_trgm) verbatim. It MUST read `FROM visible_posts p JOIN visible_users u ON p.author_id = u.id` (per the `docs/05-Implementation.md` § Shadow Ban Implementation rule), and MUST include all of: the FTS-or-trigram match clause `p.content_tsv @@ plainto_tsquery('simple', :query) OR p.content % :query OR u.username % :query`, the auto-hide filter `p.is_auto_hidden = FALSE`, the bidirectional block exclusion via two `NOT IN (SELECT ... FROM user_blocks ...)` clauses, the Premium-private-profile gate, and `ORDER BY rank DESC, p.created_at DESC LIMIT 20 OFFSET :offset`. Reading raw `FROM posts` or `FROM users` is a CI lint violation and is forbidden.

The Premium-private-profile gate SHALL be `NOT (<canonical effective-private formula>) OR EXISTS (SELECT 1 FROM follows WHERE follower_id = :viewer_id AND followee_id = u.id)`. The formula is the shared fragment (`private-profile`), including the 72 h `privacy_flip_scheduled_at > now()` grace term, so search hides exactly the authors the other private read gates hide.

#### Scenario: Viewer-blocked-author exclusion
- **WHEN** viewer V has blocked author A AND V issues a search whose query matches one of A's posts
- **THEN** A's posts are excluded from V's results via the `author_id NOT IN (SELECT blocked_id FROM user_blocks WHERE blocker_id = :viewer_id)` clause

#### Scenario: Author-blocked-viewer exclusion
- **WHEN** author A has blocked viewer W AND W issues a search whose query matches one of A's posts
- **THEN** A's posts are excluded from W's results via the `author_id NOT IN (SELECT blocker_id FROM user_blocks WHERE blocked_id = :viewer_id)` clause

#### Scenario: Mutual block — both NOT-IN clauses fire idempotently
- **WHEN** viewer V and author A have blocked each other (two `user_blocks` rows: V→A and A→V) AND V issues a search whose query matches A's posts
- **THEN** A's posts are excluded from V's results AND the query plan does not error or double-count — the two NOT-IN clauses are independent set-membership checks, satisfying both is consistent

#### Scenario: Auto-hidden posts excluded
- **WHEN** a post P satisfies the FTS predicate AND `P.is_auto_hidden = TRUE`
- **THEN** P does NOT appear in any viewer's search results

#### Scenario: Shadow-banned authors excluded via visible_users
- **WHEN** an author A has `is_shadow_banned = TRUE` AND A's post matches the FTS predicate
- **THEN** the post does NOT appear in another viewer's search results because `JOIN visible_users` filters A out

#### Scenario: Shadow-banned viewer searches their own posts
- **WHEN** a viewer V has `is_shadow_banned = TRUE` AND V issues a search whose query matches one of V's own posts
- **THEN** V does NOT see their own posts in the search results — the canonical FTS query reads `JOIN visible_users` and `visible_posts`, both of which filter out V's own author rows; the own-content bypass documented in `docs/05-Implementation.md` § Shadow Ban Implementation is for the Repository-layer "my posts" path, NOT the search endpoint
- **AND** this is intentional: search is a discovery surface, not a self-archive surface; shadow-banned users still access their own posts via the user-profile own-content path which is NOT in scope of this capability

#### Scenario: Premium private-profile gate hides posts from non-followers
- **WHEN** an author A has `subscription_status IN ('premium_active', 'premium_billing_retry')` AND `private_profile_opt_in = TRUE` AND a viewer V does NOT follow A
- **THEN** A's posts do NOT appear in V's search results

#### Scenario: Premium private-profile gate exempts followers
- **WHEN** an author A has `subscription_status IN ('premium_active', 'premium_billing_retry')` AND `private_profile_opt_in = TRUE` AND a viewer V follows A
- **THEN** A's posts DO appear in V's search results when they match the FTS predicate

#### Scenario: Free private-profile (legacy) does not hide posts
- **WHEN** an author A has `subscription_status = 'free'` AND `private_profile_opt_in = TRUE` AND no future `privacy_flip_scheduled_at` (a stale opt-in)
- **THEN** A's posts DO appear in any viewer's search results, because A is not effectively private

#### Scenario: The privacy-flip grace window hides posts from non-followers
- **WHEN** an author A has `subscription_status = 'free'` AND `privacy_flip_scheduled_at` in the future (the 72 h grace after a downgrade) AND a viewer V does NOT follow A
- **THEN** A's posts do NOT appear in V's search results, AND they DO appear for a viewer who follows A

#### Scenario: Username fuzzy match via pg_trgm
- **WHEN** the query string is `aditrioka` AND a user has `username = 'aditrioka_id'` AND that user has at least one matching post
- **THEN** the post is included in the result set via the `u.username % :query` trigram predicate
