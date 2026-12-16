## Why

A non-follower who opens a private profile reads "Profil ini privat. Ikuti untuk melihat postingannya.", then finds the same posts in the Global and Nearby tabs. The profile post list, the liked list, search and the guest feed already hide a private author's posts from people who don't follow them. Only the signed-in timelines don't, so a guest is now treated more strictly than a signed-in stranger.

The current rule is documented, not a bug (`private-profile` § "Private-profile read-hiding is limited to the listed gates", `docs/05` § Effective private). The operator decided on 2026-12-16 to change it. Staging has no effectively private user today, so nothing is exposed while this is open.

## What Changes

- **Nearby and Global** leave out posts by an effectively private author unless the viewer follows that author. The author still sees their own posts.
- "Effectively private" keeps its one definition: a Premium opt-in, or the 72-hour window after Premium ends. Both queries interpolate the shared `effectivePrivateSql` fragment.
- **Following** does not change. It lists only followed authors, so the gate could never remove a row.
- **Deleted accounts:** a public account's posts stay in the feeds as "Akun Dihapus", as today. A private account's posts do not become public when the account is deleted: deletion removes every follow, so they leave Nearby and Global while the account still counts as private.
- The other reads that can carry a private author's post (post detail, edit history, replies, like count, chat cards, notifications) are listed and decided one by one in `design.md` D4. None of them is gated here.
- Spec sentences that the code outgrew since `account-deletion-tombstone` are corrected: all three signed-in timelines read the author's name from `users`, not `visible_users`, and a deleted account's posts cannot appear in Following, because its follows are deleted with it.

No migration, no new route, no wire change, no new string.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `private-profile`: Nearby and Global move from the "not hidden" list to the gates. The scenario that pinned the opposite is replaced.
- `nearby-timeline`: the canonical query's visible arm gains the private gate.
- `global-timeline`: the same gate; "every visible author" now means every author the viewer may see.
- `following-timeline`: states why this feed has no private gate; the author's name comes from `users`, as the code already does.
- `account-hard-delete-worker`: a deleted private account's posts do not surface in Nearby and Global.

## Impact

- **Backend:** `JdbcPostsTimelineRepository` and `JdbcPostsGlobalRepository` (one clause and one bind each); `CreatePostService` draws post ids from a secure random generator (`design.md` D4).
- **Mobile, admin:** no code change. The feeds simply return fewer rows. The admin panel reads raw tables and is not affected.
- **Docs:** `docs/02` § Privacy Tiers and § Shared Timeline Mechanics, `docs/05` § Effective private, § Follows and both canonical timeline queries, `docs/06` § Account Deletion.
- **Performance:** no new index; measured plans are in `design.md` D3.
