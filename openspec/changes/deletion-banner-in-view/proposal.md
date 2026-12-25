## Why

"Hapus akun" is the last row of Pengaturan. After "Ya, hapus akun" the server schedules the deletion and the restore banner appears, but at the very top of the list, out of view. On screen the dialog closes, the list shifts a little, and nothing says that the account is now scheduled for deletion, or how to undo it. Found in the final app test (STG-40).

## What Changes

- After a confirmed deletion the screen scrolls to the restore banner, once.
- Nothing else changes: the texts, the server call, the banner itself, and a deletion that was already pending when the screen opens.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-settings`: the restore banner comes into view right after the user schedules a deletion.

## Impact

- Mobile only: `SettingsScreen.kt`, `SettingsAccountDeletionViewModel.kt` (Android and iOS). No new text, no backend, wire, schema or admin change.
