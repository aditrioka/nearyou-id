## Why

Four small gaps are left on the post screens. Each was found while the screens were rebuilt, and each was reported instead of fixed.

- "Edit postingan" opens without the cursor in the text, so the viewer has to tap the field first. The composer, which looks the same, has the focus at once.
- A post that is on its way is cancelled when the viewer closes the composer. The app does not ask in that moment, because the server may already have the text. So the text can be lost without a word, or the post is there and the feed does not show it.
- A search result whose read failed opens the post without its city, and the city never comes, although the screen reads the post again a moment later.
- Post detail asks the server for the like count in a request of its own. The read it does anyway already carries the same number.

## What Changes

- The text field of "Edit postingan" has the focus and the cursor behind the text when the editor opens. Screen readers hear the name of the screen.
- Closing the composer no longer cancels a post that is on its way. When it arrives, the feeds reload.
- Post detail shows the city from its freshness read when the entry did not know it.
- Post detail no longer calls `GET /api/v1/posts/{post_id}/likes/count`. The endpoint stays.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-post-editing`: the editor's field has the focus on entry.
- `mobile-post-creation`: a post on its way survives closing the composer, and the feeds reload when it arrives.
- `mobile-post-detail`: no separate like count request; the freshness read brings a missing city.

## Impact

- `:mobile:app` common code: `screens/post/`, `post/` (the like, single post and post detail clients) and the `PostCreationRoute` entry in `AppEntryProvider.kt`.
- No new string, no backend, wire, schema or dependency change. No admin surface: nothing here is an operator matter. No operator task.
- Part of #577: the composer was one of the view models listed there.
