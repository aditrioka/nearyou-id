## Why

Since `profile-edit` (#618) any user can set their own display name. A user can call themselves "NearYou Official" or "Admin NearYou", or take the name that deleted accounts show ("Akun Dihapus"), and message people under it (#622). Usernames have a reserved list, display names have none.

Operator decision (2026-12-20): reject display names that imitate the brand, our staff or the deleted-account label, with a small reserved list, an error code of its own and its own message in the app. A verified badge is not part of this.

## What Changes

- **A reserved-name check in `PATCH /api/v1/user/profile`.** It runs on the sanitized, length-guarded name and before keyword moderation. A match rejects the whole save with `400 display_name_reserved` and writes nothing.
- **The list is short and lives in one Kotlin file**, in three groups: brand names (rejected anywhere in the name), staff and placeholder words (rejected as a whole word), and general words such as "Official" or "Support" (rejected only when the whole name is made of them).
- **Comparison ignores presentation**: case, Unicode variants, accents, invisible characters, spaces and punctuation between letters, repeated letters and simple look-alike characters.
- **Nobody is locked out of their own profile.** A save that keeps the stored name is not checked, so a user who already has such a name can still change the bio. Existing names are not changed.
- **The app shows its own message** for the new code, marks the name field and keeps the typed text. An older app treats the code as any other `400` and shows its "not valid" message.
- **Signup is unchanged for users.** The display name is always the generated username. The unused `displayNameOverride` input of the generator is removed, so no other name can enter there unchecked, and a test proves that no word combination of the generator is reserved.

## Capabilities

### New Capabilities

_None._

### Modified Capabilities

- `profile-edit`, ADDED: "Reserved display names are rejected".
- `profile-edit`, MODIFIED: the failed-save cap (a reserved name is a failed save), the mobile data seam (new outcome) and the Edit Profil screen (new message).
- `auth-signup`, ADDED: "The signup display name is the generated username".

## Impact

- **Backend**: new `user/ReservedDisplayNames.kt`; `UserProfileUpdateService`, `UserProfileUpdateRepository` (an own-row name read, only when a name matches the list) and `UserProfileUpdateRoutes`; `auth/signup/UsernameGenerator.kt` loses an unused parameter.
- **Wire contract**: one new error code, `display_name_reserved`, on an existing endpoint. No field changes.
- **Mobile**: `ProfileEditFlow`, `ProfileEditRepository`, `EditProfileUiState`, `EditProfileViewModel`, `EditProfileScreen` and one string.
- **Admin**: none. The list is policy in code, changed by a pull request. `reserved_usernames` and its admin editor stay username-only.
- **Schema**: none. No migration.
- **Docs**: `docs/02` § Content limits, `docs/05` (the `display_name` column note) and `docs/06` § Profile Text Moderation.
- Closes #622.
