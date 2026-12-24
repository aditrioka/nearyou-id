## MODIFIED Requirements

### Requirement: Post header shows a follow toggle on another author's post

The post header SHALL render a follow toggle after the author identity (mockup frame 7 `.head` · `btn tonal sm`) when, and only when, the single-post freshness read has resolved all of:

- `isAuthor = false` (never on the viewer's own post);
- a non-null `authorUserId`;
- a non-null `followedByViewer` (`single-post-read`).

While the read is in flight, after it degrades to `Unavailable`, or against a backend that omits `followedByViewer`, the toggle SHALL be absent (the graceful absence of the Edit, Block and identity-tap affordances). A post whose author is blocked in either direction never resolves (the read answers the constant `404`), so it never shows the toggle.

The toggle SHALL have exactly two states, using the shipped profile copy: `stringResource(Res.string.profile_follow)` ("Ikuti", filled in `primary`) when the viewer does not follow the author, and `stringResource(Res.string.profile_unfollow)` ("Mengikuti", outlined) when they do. There is no pending state: follows are immediate (`follow-system`) and a private profile gates reads only (`private-profile`). The button SHALL be the shared `ui/components/FollowToggle` that the follow-list rows use (36 dp tall at the normal text size and taller with larger text, 16 dp horizontal padding, bold label, the M3 48 dp minimum touch target), separated from the identity by 12 dp. The identity itself stays the profile tap target (§ "Post header identity row opens the author profile"); the toggle is a separate target.

Activating the toggle SHALL:

1. no-op while a previous toggle is in flight (the toggle renders disabled meanwhile);
2. flip the shown state optimistically and claim the in-flight slot synchronously, before any request;
3. call the shipped `ProfileFlow.follow(authorUserId)` (when not following) or `ProfileFlow.unfollow(authorUserId)` (when following) under `withContext(NonCancellable)`, so the write completes even if the screen is popped mid-request (docs/11 § 2.2);
4. settle through the shared `FollowToggleOutcome.settle(previouslyFollowed)` mapping: `Followed` / `Unfollowed` keep the confirmed value; `RateLimited` reverts and surfaces `ProfileMessage.FOLLOW_RATE_LIMITED`; `TargetGone` (the follow-POST constant `404`) reverts and surfaces `ProfileMessage.TARGET_UNAVAILABLE`; `NetworkError` reverts silently.

A surfaced message SHALL render in the screen's snackbar through the shared `ProfileMessage.resource()` mapping and SHALL be a nullable one-shot state field cleared by a callback (no event bus). The resume-time freshness read SHALL NOT overwrite the shown follow state while a toggle is in flight, nor with a value read before the most recent toggle; its other fields apply as before. The `authorUserId` remains a request argument only, never rendered or logged.

#### Scenario: Another author's post shows "Ikuti" once the freshness read resolves

- **GIVEN** a freshness read resolving `isAuthor = false`, `authorUserId = "A"`, `followedByViewer = false`
- **WHEN** the detail surface renders
- **THEN** the header shows a toggle labelled "Ikuti" beside the author identity

#### Scenario: A followed author shows "Mengikuti"

- **GIVEN** a freshness read resolving `isAuthor = false`, `authorUserId = "A"`, `followedByViewer = true`
- **WHEN** the detail surface renders
- **THEN** the header toggle is labelled "Mengikuti"

#### Scenario: The viewer's own post shows no follow toggle

- **GIVEN** a freshness read resolving `isAuthor = true`
- **WHEN** the detail surface renders
- **THEN** no node with text "Ikuti" or "Mengikuti" exists in the header AND no follow request is issued

#### Scenario: No toggle before or without a resolved freshness read

- **GIVEN** a freshness read that degraded to `Unavailable`, OR one that resolved `authorUserId` but no `followedByViewer`
- **WHEN** the detail surface renders
- **THEN** no follow toggle node exists

#### Scenario: Following is optimistic and settles

- **GIVEN** the toggle shows "Ikuti" for author "A"
- **WHEN** the toggle is tapped and `follow("A")` returns `Followed`
- **THEN** the toggle reads "Mengikuti" immediately (before the request completes) and stays "Mengikuti" AND exactly one `follow("A")` was issued

#### Scenario: Unfollowing is optimistic and settles

- **GIVEN** the toggle shows "Mengikuti" for author "A"
- **WHEN** the toggle is tapped and `unfollow("A")` returns `Unfollowed`
- **THEN** the toggle reads "Ikuti" AND exactly one `unfollow("A")` was issued

#### Scenario: A failed follow reverts

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `NetworkError`
- **THEN** the toggle reads "Ikuti" again AND no message is shown

#### Scenario: A rate-limited follow reverts with the rate-limit message

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `RateLimited`
- **THEN** the toggle reads "Ikuti" again AND a snackbar shows `stringResource(Res.string.profile_follow_rate_limited)`

#### Scenario: A gone target reverts with the neutral unavailable message

- **GIVEN** the toggle shows "Ikuti"
- **WHEN** the toggle is tapped and the follow returns `TargetGone`
- **THEN** the toggle reads "Ikuti" again AND a snackbar shows `stringResource(Res.string.profile_action_user_unavailable)`

#### Scenario: A second tap while in flight is ignored

- **GIVEN** a follow request in flight
- **WHEN** the toggle is activated again
- **THEN** no second follow / unfollow request is issued

#### Scenario: The follow write survives a pop

- **GIVEN** a follow request in flight
- **WHEN** the post-detail entry is popped (its `ViewModelStore` cleared) before the request returns
- **THEN** the follow request still runs to completion

#### Scenario: A resume read does not clobber a newer toggle

- **GIVEN** a freshness read that started while `followedByViewer = false`, then a tap that settled on `Followed`
- **WHEN** that read returns `followedByViewer = false`
- **THEN** the toggle still reads "Mengikuti" AND the read's content / `editedAt` are applied

#### Scenario: A read that started during the write does not undo the settled toggle

- **GIVEN** a follow tap whose request is in flight AND a freshness read that starts before the request settles
- **WHEN** the request settles on `Followed` AND the read then returns `followedByViewer = false`
- **THEN** the toggle still reads "Mengikuti"
