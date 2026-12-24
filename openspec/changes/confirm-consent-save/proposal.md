## Why

On Pengaturan › Privasi › "Privasi & data" a successful save shows nothing. "Simpan" is disabled for a moment and enabled again, so the user cannot tell a saved choice from a tap that did nothing, and a screen reader says nothing. `mobile-settings` already asks for "`200` → persist + confirm"; the confirmation was never built, and the spec does not say what it looks like.

## What Changes

- A successful save shows the snackbar "Pilihan tersimpan" (new text, approved by the operator on 24 December 2026). A screen reader announces it.
- Every successful save shows it once. A second save shows it again; a rotation or a return to the page does not.
- A new save takes the message of the previous one away, so the confirmation and the error never stand together.
- Found while reviewing: a save that is refused because the save of an earlier visit is still running ended in silence. It shows the existing error text.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-settings`: the consent settings requirement says what "confirm" means.

## Impact

- `:mobile:app` common code: `ConsentSettingsScreen.kt`, `ConsentSettingsViewModel.kt`.
- `:shared:resources`: one new string, `settings_consent_saved`.
- Mockup board: frame 27.
- The consent page at sign-up does not change: it moves on to the next page after saving.
- No backend, wire, schema, admin or dependency change.
