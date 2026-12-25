## Context

`PostDetailViewModel.refreshPost()` calls `GET /api/v1/posts/{id}` on every `ON_RESUME`. The server answers with `liked_by_viewer`, `like_count`, `reply_count` and `imageUrl`, but `SinglePostDto` does not declare them. Two entries open the detail with defaults for these values: the shared-post card in a chat, and a search result whose by-id read failed.

Every other entry (feeds, profile, notification, resolved search result) opens with real values, and nothing visible may change for them.

## Goals / Non-Goals

**Goals:** right values after the read, for every entry; a late answer never undoes a newer action.

**Non-Goals:** dropping the separate `/likes/count` request, which the freshness read makes redundant; the city of a search fallback; correcting the heart of a feed card that is out of date; asking before an unsaved edit is lost.

## Decisions

### D1: Use the read that is already there

*Alternative:* read the full post before opening the detail, as notifications and search do. The card would then wait for the network, and the search fallback, which exists because that read failed, would stay wrong.

### D2: The read sets the heart only when the entry does not know it

The two entries with defaults are exactly the ones without a like count (`PostDetailRoute.likeCount == null`), because every wire that has the like state has the count too. For them the read's `liked_by_viewer` is shown.

For the others the heart stays as it is. A like tapped on a feed card may still be on its way to the server when the detail opens, and the detail cannot see that. The read would then empty the heart the viewer just filled.

A tap in the detail also outranks the read. A tap that failed does not: it changed nothing on the server. If the read answers while the failing tap is still on its way, the heart goes back to the default and the next resume corrects it.

### D3: The like count is adjusted to the shown heart, not guarded by a version

The read's like state and like count come from one answer, so they belong together. The ViewModel keeps both as they came, next to its own heart, and derives the shown number with the shared `afterLikeChange(read state, shown state)`. A tap and the undo of a failed tap only change the heart. This is right whether the answer was made before or after the viewer's tap reached the server, so no version counter is needed. It also covers the reported "tap on the wrong heart raises the number": the read says liked with 13, the viewer's tap says liked, the number is 13.

*Alternative:* the `followVersion` pattern. It would drop an answer that overlapped a tap, and the number would stay wrong until the next resume.

The separate `/likes/count` request brings a number without a like state. It may be older than a like that the viewer pressed on the feed card or here, so it now only fills in a number that is not known yet. The freshness read corrects a known one.

### D4: The reply count is dropped when it overlaps the viewer's own reply

A count alone does not say whether it already holds the viewer's reply. So this value follows the `followVersion` idea: the read's reply count is used only when no reply or reply delete of the viewer was on its way at any time during the read. Several deletes can run at once, so the guard is two counters, sent and answered.

When the count is dropped, the local number stays, and the next resume brings the server's. For a post opened from a chat that means the count is too low if the viewer sends a reply before the first read answers. That needs a read slower than typing and sending, so a second read is not worth its code.

### D5: No image in the answer keeps the image that is shown

A text-only post has no `imageUrl` key, and neither would an older server send one. An image cannot be removed from a post, so keeping the known one is safe.

## Risks / Trade-offs

- The server leaves replies of a shadow-banned viewer out of `reply_count`, for the viewer too. After their own reply the detail counts one up, and the next resume shows the server's number, as the feeds already do.
- The image and the subhead's number appear a moment after the text when a post is opened from a chat, and the replies move down by the height of the image. This is the price of opening at once.
