## Why

"Hapus akun" is the last row of Pengaturan. After "Ya, hapus akun" the server schedules the deletion and the restore banner appears, but at the very top of the list, out of view. On screen the dialog closes, the list shifts a little, and nothing says that the account is now scheduled for deletion, or how to undo it. Found in the final app test (STG-40).

The same test found that a screen reader says "Lihat daftar pengikut" on the counts of a profile and never the count: the content description replaces the visible text.

## What Changes

- After a confirmed deletion the screen scrolls to the restore banner, once.
- The two tappable counts on a profile keep their visible text for screen readers; what a tap does becomes the click label.
- Nothing else changes: the texts, the server call, the banner itself, and a deletion that was already pending when the screen opens.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-settings`: the restore banner comes into view right after the user schedules a deletion.
- `mobile-profile`: a screen reader hears the follower and following counts.

## Impact

- Mobile only: `SettingsScreen.kt`, `SettingsAccountDeletionViewModel.kt`, `ProfileHeader.kt` (Android and iOS). No new text, no backend, wire, schema or admin change.
