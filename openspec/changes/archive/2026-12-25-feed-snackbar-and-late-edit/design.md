## Context

The feed screens have no `Scaffold` of their own. `TimelineActionsOverlay` draws the one snackbar of a feed at the bottom of the feed's box, and `HomeScreen` draws the composer button over the pager. Neither knows of the other.

The feeds already follow an edit through `PostChanges`. Post detail only wrote to it.

## Decisions

### D1. The host that draws the button says how much room it takes

`HomeScreen` provides `LocalFeedButtonSpace` (button and margin; 0 on a tablet) and the overlay adds it below the snackbar. Both already keep clear of the system navigation area. This is Material's rule: a snackbar appears above the FAB.

Alternatives: a parameter on each of the three feed screens says the same thing three times. A `Scaffold` in `HomeScreen` would add a second inset owner, which `mobile-home-tab-host` forbids. Hiding the button while a snackbar shows would move the control the viewer may be about to tap.

`ConversationListScreen` has a round button too, but no snackbar.

### D2. Post detail listens to `PostChanges`

When an entry for its post holds a text that the screen does not show, the screen takes that text, and "Diedit" when the entry has it. Without it the screen starts the freshness read, which brings it. The screen's own reads record the text it already shows, so they start nothing.

A read that was running while an edit was recorded keeps its hands off the text and "Diedit". The read that follows brings both. One post can be open twice (Sekitar, then the author's profile); the read that answers first is recorded, and the other page takes its text and "Diedit" from there.

The normal way back from the editor now reads the post twice: once when the save ends and once on resume. Both are the same small GET.
