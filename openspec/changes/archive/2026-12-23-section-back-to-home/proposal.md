## Why

On Android, system back on Notifikasi, Pesan or Profil closes the app. People expect back to return to the first section, and since Pesan became a section (`chat-bottom-nav-section`) a chat user hits this often. No spec describes section back today.

Four small defects found while checking recent mobile changes sit in the same screens, so they ship together:
- the feed tab "Mengikuti" breaks inside the word at the largest text sizes;
- the avatar on a reply is announced as a button without a name;
- a chat thread opened offline never gets the partner's city or menu once the connection is back;
- on iPhone, a conversation row speaks its unread number twice.

## What Changes

- **Android back from a section selects Beranda.** With Notifikasi, Pesan or Profil selected and nothing pushed on top, system back (button or gesture) does what a tap on Beranda does. On Beranda, back leaves the app as before. Pushed screens, sheets, dialogs and the keyboard still go first. iOS and the guest home do not change.
- **The feed tab labels stay whole on one line at every text size**, on the signed-in and the guest home. They shrink together to one shared size, as the bottom bar labels already do. At normal text size nothing changes.
- **The reply avatar is touch-only.** The name line is the one spoken profile target.
- **A thread whose partner read failed reads it again** as soon as a first page of messages loads.
- **The unread badge of a conversation row speaks only its description**, not the number after it.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-home-tab-host`: adds the section back behaviour and the rule for feed tab labels at large text sizes.
- `mobile-chat`: the partner read runs again after a failed one when the first page loads; the badge number leaves the spoken row.
- `mobile-post-detail`: the reply avatar carries no click action for screen readers.

## Impact

- `:mobile:app` only: `AppShellScreen`, `AppEntryProvider`, `HomeScreen`, `PostDetailReplies`, `ChatThreadViewModel`, `ConversationListScreen`, and `SharedLabelSize` moved from the shell to `ui/components`.
- Docs: `docs/03-UX-Design.md` (section back, label rule); `docs/11-Engineering-Standards.md` § 2.3 (a back handler under pushed screens is off while its entry is not on top).
- No backend, wire, schema, string or dependency change. No admin surface.
