## 1. Before code

- [ ] 1.1 Tests first: the new cases of 2.3 fail on the unchanged service

## 2. Backend

- [ ] 2.1 `PostRepository` / `JdbcPostRepository`: `findPlacePosition` returns the oldest shown position of the author within a distance of a point, deleted and hidden rows included, with a time limit of 5 seconds; `@AllowRawPostsRead` and `@AllowMissingBlockJoin` with the reason of D3 (D1, D2, D3)
- [ ] 2.2 `CreatePostService`: the lookup runs after moderation and before the density gate; the shift is calculated only for a new place (D1, D4)
- [ ] 2.3 `PostPlacePositionTest`, one case per scenario of `coordinate-jitter`: same place, 240 m away, 1,300 m away, a line of twelve posts, the oldest and not the nearest, only the shown position is compared, a deleted and a hidden post, another author, the density gate, a failed lookup, the time limit, no position in the error
- [ ] 2.4 `CreatePostServiceTest`: the first post at a place stays in 50 to 500 m (existing case); `PostCreationCallOrderTest`: the lookup is after the moderator and before the density gate
- [ ] 2.5 Existing create, density, image and rate limit tests pass unchanged

## 3. Docs

- [ ] 3.1 `docs/05` § Jitter Generation (the rule, the 50 to 500 m formula, changing the secret), § Coordinate Storage Policy, § Query Rules
- [ ] 3.2 `docs/02` § Coordinate Storage Policy; `docs/08` (post creation item, test list, precision, secret); `docs/07` § Log settings; `docs/10` secret line; `dev/README.md`; the comment in `CoordinateJitterRule`; the note on the mockup board

## 4. Verify and ship

- [ ] 4.1 Plan of the lookup on a large synthetic data set: ordinary place, busy place, author with many posts (D5)
- [ ] 4.2 Local end-to-end check with the real server: several posts by one account from one place show one distance to another account in Nearby (synthetic positions)
- [ ] 4.3 Local gate on fresh containers (docs/13 §5), plus `:infra:supabase:test`
- [ ] 4.4 Four-lens review and one regression scan; the review line is in the PR body
- [ ] 4.5 Archive on the same PR, with the Purpose of `coordinate-jitter` and `post-creation` updated by hand (a delta cannot change it)
