## 1. Before code

- [x] 1.1 Operator confirms `design.md` D4 (reads that stay open): confirmed 2026-12-16
- [x] 1.2 Tests first: `TimelinePrivateAuthorGateTest` fails on the unchanged queries in every gate case and passes in the cases that must not change

## 2. Backend

- [x] 2.1 `JdbcPostsTimelineRepository` and `JdbcPostsGlobalRepository`: the gate in the visible arm (D1), in the `IN` form (D3), with the reason in a comment
- [x] 2.2 Comment in `JdbcPostsFollowingRepository`: why this feed has no gate (D2)
- [x] 2.3 `CreatePostService`: post ids from a secure random generator, because the id is the only barrier on post detail (D4)

## 3. Tests

All in `TimelinePrivateAuthorGateTest` (database) on both timelines unless another file is named. Every "hidden" case also checks an older public post, so an empty page cannot pass.

- [x] 3.1 Non-follower, follower and the author; only the viewer's own follow lifts the gate; following opens it and unfollowing closes it
- [x] 3.2 `premium_active`, `premium_billing_retry` and the 72-hour window hide; a Free account with an old opt-in, an elapsed window, and Premium without the opt-in do not
- [x] 3.3 A block still hides the post from a follower
- [x] 3.4 Deleted accounts: a public one stays listed, a private one is not; `AccountHardDeleteWorkerTest` pins that the tombstone keeps the three privacy columns
- [x] 3.5 Pagination: hidden posts between listed ones shorten no page and break no cursor
- [x] 3.6 Following lists a private author only while followed
- [x] 3.7 `ProfilePostsRoutesTest`: the case that pinned the old rule now expects the post to be absent over HTTP on both timelines, and a follower to see it; `SinglePostRoutesTest` pins that the single-post read answers `200` to a non-follower. Follower and following counts of a private account stay visible
- [x] 3.8 `JdbcPostsGuestRepositoryTest`: the signed-in half of the private-author case now needs a follower
- [x] 3.9 `TimelineSelfArmLiteralTest`: the self arm is unchanged; both queries use the shared formula and the `IN` form; exactly six reads carry the gate, so adding one to a by-id read or to Following fails

## 4. Query plans

- [x] 4.1 Measure both timelines before and after, first page and cursor page, at 10 % and 90 % private authors (D3)

## 5. Docs

- [x] 5.1 `docs/05`: § Effective private, § Follows rules, the canonical Nearby and Global queries, a line at Following
- [x] 5.2 `docs/02`: § Privacy Tiers and § Shared Timeline Mechanics
- [x] 5.3 `docs/06`: one line at § Account Deletion for private accounts
- [x] 5.4 At archive, correct the Purpose text of `private-profile` ("Signed-in timelines … stay unhidden") and of `account-hard-delete-worker` (private accounts leave the feeds)

## 6. Verify and ship

- [x] 6.1 Local gate on fresh containers (docs/13 §5)
- [x] 6.2 Four-lens review; fixes applied; the review line is in the PR body
- [x] 6.3 Local end-to-end run on Android against a local backend: non-follower, follower and author on Nearby and Global, with before/after images
- [x] 6.4 After 1.1: archive on the same PR; the merge waits for green CI and the operator
