## Context

`leaveAskingFirst` in `PostWriting.kt` holds the back handler, the flag and the dialog for the composer and for "Edit postingan". `EditProfileScreen` wires its ✕ straight to the pop and has no back handler. Its save already runs to the end when the screen is left (`NonCancellable`).

## Goals / Non-Goals

**Goals:** no changed name or bio is lost without a question, asked in the same way as for a post.

**Non-Goals:** keeping a draft of the profile; a question in "Ganti username", which has one short field and asks before the change is made, not before leaving.

## Decisions

### D1: The shared question, with the strings of "Edit postingan"

"Buang perubahan ini?" and "Perubahanmu belum disimpan dan akan hilang." say nothing about a post, so the screen uses them as they are. A copy with a profile prefix would be the same text twice.

### D2: A change is what "Simpan" would send

The state already compares both fields, trimmed, with the loaded values. The same comparison decides about the question, so the question and "Simpan" cannot disagree. The one difference: a text that cannot be saved (an emptied name, a bio over the limit) is a change too and asks, although "Simpan" is off.

### D3: No question while a save is on its way, or after it

The server may already have the text, so "Perubahanmu belum disimpan" could be wrong. After a failed save the question is asked again.

### D4: Only the screen on top asks

A tapped push notification can put a screen over the editor. The question, and system back with it, belong to `EditProfileRoute` only while it is the last entry of the root back stack. The ✕ follows the same rule, so a second tap while the screen slides away does not bring the dialog back.

## Risks / Trade-offs

- With a change the back gesture shows no preview of the screen below, as in the composer.
- When the viewer leaves during a save and that save fails, nobody tells them, as today and as for a post.
