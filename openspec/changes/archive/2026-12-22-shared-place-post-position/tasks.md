## 1. Before code

- [x] 1.1 Red run: with a service that ignores the lookup, the cases of 2.3 that need a shared position fail (another place and another author pass either way)

## 2. Backend

- [x] 2.1 `PostRepository` / `JdbcPostRepository`: `findPlacePosition` returns the oldest shown position of the author within a distance of a point, deleted and hidden rows included, with a time limit of 5 seconds; `@AllowRawPostsRead` and `@AllowMissingBlockJoin` with the reason of D3 (D1, D2, D3)
- [x] 2.2 `CreatePostService`: the lookup runs after moderation and before the density gate; the shift is calculated only for a new place (D1, D4)
- [x] 2.3 `PostPlacePositionTest`, one case per scenario of `coordinate-jitter`: same place, 240 m away, 1,300 m away, a line of twelve posts, the oldest and not the nearest, the lower id at the same time, only the shown position is compared, a deleted and a hidden post, another author, the density gate, a failed lookup, the time limit through the route (normal server error, no position in the response or the log). The 240 m case and the line of posts also check the 750 m limit
- [x] 2.4 `CreatePostServiceTest`: the first post at a place stays in 50 to 500 m (existing case); `PostCreationCallOrderTest`: the lookup is after the moderator's reject and before the density gate; `PostEditServiceTest`: an edit leaves both positions as they are
- [x] 2.5 Existing create, density, image and rate limit tests pass; only the tolerance of the 50 to 500 m check in `CreatePostServiceTest` is wider (sphere and WGS84 differ by up to 0.6%)

## 3. Docs

- [x] 3.1 `docs/05` § Jitter Generation (the rule, the 50 to 500 m formula, changing the secret), § Coordinate Storage Policy, § Query Rules, § Layer 4
- [x] 3.2 `docs/02` § Coordinate Storage Policy; `docs/08` (post creation item, test list, precision, secret); `docs/07` § Log settings; `docs/10` secret line; `dev/README.md`; the comment in `CoordinateJitterRule`; the note on the mockup board; the `JITTER_SECRET` comment in `dev/.env.example`

## 4. Verify and ship

- [x] 4.1 Plan of the lookup on a large synthetic data set: ordinary place, busy place, author with many posts (D5)
- [x] 4.2 Local end-to-end check with the real server: several posts by one account from one place show one distance to another account in Nearby (synthetic positions). No staging step: the change has no migration, no configuration and no new dependency
- [x] 4.3 Local gate on fresh containers (docs/13 §5), plus `:infra:supabase:test`
- [x] 4.4 Four-lens review and one regression scan; the review line is in the PR body
- [x] 4.5 Archive on the same PR, with the Purpose of `coordinate-jitter` and `post-creation` updated by hand (a delta cannot change it)
