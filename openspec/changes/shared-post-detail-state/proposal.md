## Why

A post opened from its shared card in a chat shows "0 balasan", an empty heart on a post the viewer already likes, and no image. A tap on that wrong heart also raises the number by one. The card's snapshot does not hold these values, so post detail opens with defaults and never replaces them. A search result whose by-id read failed opens the same way.

The right values are already there. Post detail reads the post from the server every time it is shown, and that answer holds the like state, both counts and the image. The app throws them away.

## What Changes

- Post detail takes the like state, the like count, the reply count and the image from the read it already makes. No new request, and the post still opens at once.
- A slow answer never undoes something newer: a like or unlike, a reply just sent, a reply just deleted.
- The heart and the number always belong together, also when the viewer taps before the answer is there.
- A failed read keeps what is shown, as before.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-post-detail`: the freshness read also brings the like state, both counts and the image.
- `mobile-chat-embedded-posts`: what a post opened from a card shows first, and what the read adds.
- `mobile-search`: the fallback's defaults are corrected by the freshness read.

## Impact

- `:mobile:app` common code: the minimal single-post DTO and its mapping, `PostDetailViewModel`, the image source in `PostDetailScreen`, comments in `AppEntryProvider.kt` and `NavKeys.kt`.
- No backend, wire, schema, string or dependency change. No admin surface. No visual change, so no mockup frame is affected.
