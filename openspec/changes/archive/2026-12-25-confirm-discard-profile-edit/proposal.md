## Why

"Edit Profil" closes at once when the viewer taps the ✕ or goes back, also when they already changed the name or the bio. The change is gone, without a question. The composer and "Edit postingan" ask first in that situation. It was seen on a real phone, and `confirm-discard-post-edit` left it open on purpose.

## What Changes

- Leaving "Edit Profil" with a changed name or bio asks first: "Buang perubahan ini?" with "Buang" and "Lanjut menulis". This holds for the ✕, the system back button and the back gesture.
- Without a change, and while a save is on its way, the screen closes at once, as today.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `profile-edit`: leaving the Edit Profil screen asks before unsaved changes are lost.

## Impact

- `:mobile:app` common code: `EditProfileScreen`, `EditProfileUiState`, and the `EditProfileRoute` entry in `AppEntryProvider.kt`. The question itself is the shared one in `PostWriting.kt`, unchanged.
- No new string: title, text and buttons are the ones of "Edit postingan".
- Mockup frame 8 and `docs/03-UX-Design.md` name the question.
- No backend, wire, schema or dependency change. No admin surface. No operator task.
