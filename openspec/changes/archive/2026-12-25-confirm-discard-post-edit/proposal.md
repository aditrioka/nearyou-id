## Why

"Edit postingan" closes at once when the viewer taps the ✕ or goes back, also when they already changed the text. The change is gone, without a question. The composer, which looks the same, asks first in that situation.

The one who loses text most easily is a viewer without Premium. They can open the editor and type, and learn only on "Simpan" that editing needs Premium. One back press after that, and the text is gone.

## What Changes

- Leaving the editor with a changed text asks first: "Buang perubahan ini?" with "Buang" and "Lanjut menulis". This holds for the ✕, the system back button and the back gesture.
- Without a change, and while a save is on its way, the editor closes at once, as today.
- Leaving while a save is on its way no longer cancels that save.
- The composer and the editor use one shared question.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-post-editing`: leaving the editor asks before unsaved changes are lost.

## Impact

- `:mobile:app` common code: `EditPostScreen`, `EditPostViewModel`, `PostCreationScreen` and `PostWriting.kt` in `screens/post/`, and the `EditPostRoute` entry in `AppEntryProvider.kt`.
- `:shared:resources`: two new strings. The two button texts are the composer's.
- Mockup frame 6 and `docs/03-UX-Design.md`: they also name the editor's question.
- No backend, wire, schema or dependency change. No admin surface. No operator task.
