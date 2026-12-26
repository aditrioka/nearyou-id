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

The same reason as in the composer: the server may already have the text, so "Perubahanmu belum disimpan" could be wrong. That is only fair when leaving does not cancel the save. It did: closing the editor clears its ViewModel and aborted a request that was not out yet, and the text was lost without a word. The save now runs under `NonCancellable`, the rule of docs/11 § 2.2 for writes (`EditPostViewModel` was still on the list of #577).

After a success the screen closes by itself, and the ✕ on the screen that is sliding away must not open a dialog.

After a failed save the question is asked again.

### D4: Only the screen on top asks

The paywall can lie over the editor (the Premium gate). The handler is on only while `EditPostRoute` is the last entry of the root back stack, as for the composer. The ✕ follows the same rule, so a second tap while the screen slides away after "Buang" does not bring the dialog back. This holds for the composer too, where the dialog could flash in that moment.

## Risks / Trade-offs

- With a changed text the back gesture shows no preview of the screen below, as in the composer.
- When a save reached the server but its answer was lost, the next "Simpan" says that there is nothing to change, and leaving still says that the change is not saved. Nothing is lost then, and it is too rare for more code.
- When the viewer leaves during a save and that save fails, nobody tells them. The composer does the same.
- After a rotation the open question is gone, but the text is still there and the question can be asked again.
