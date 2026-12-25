## Context

`PostCreationScreen` asks before a draft is lost (`mobile-post-creation`, "Leaving the composer asks before a draft is lost"). It holds a back handler, a flag and a private dialog for that. `EditPostScreen` wires its ✕ straight to the pop and has no back handler. Both screens already share their parts in `PostWriting.kt`.

## Goals / Non-Goals

**Goals:** no changed text is lost without a question; both writing screens ask in the same way.

**Non-Goals:** keeping a draft of an edit; the same question in "Edit profil", which also closes without one; giving the editor the focus on entry; telling a viewer without Premium before they type.

## Decisions

### D1: One shared question in `PostWriting.kt`

The back handler, the flag and the dialog move out of `PostCreationScreen` into one composable that both screens call. Each screen passes its own condition, title and text. The composer's test tag and strings stay, so its tests stay as they are and guard the move.

*Alternative:* copy the block into the editor. Two copies of one rule drift apart.

### D2: A change is a text that differs from the opened one, without the spaces around it

The editor compares its text with `EditPostRoute.initialContent`, both trimmed. The server trims too and would answer such a text with `no_changes`, and a keyboard often adds a space after a word. A text that was changed and changed back is not a change.

An emptied field is a change and asks. This differs from the composer, where an empty field has nothing to lose.

### D3: No question while a save is on its way, or after it

The same reason as in the composer: the server may already have the text, so "Perubahanmu belum disimpan" could be wrong. After a success the screen closes by itself, and the ✕ on the screen that is sliding away must not open a dialog.

After a failed save the text is not saved, so the question is asked again.

### D4: System back belongs to the screen on top

The paywall can lie over the editor (the Premium gate). The handler is on only while `EditPostRoute` is the last entry of the root back stack, as for the composer.

## Risks / Trade-offs

- With a changed text the back gesture shows no preview of the screen below, as in the composer.
- After a rotation the open question is gone, but the text is still there and the question can be asked again.
