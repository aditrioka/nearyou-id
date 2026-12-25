## Why

On iPhone, VoiceOver does not announce the app's snackbars. A user who does not see the screen never learns that a post could not be deleted, a report was sent or a limit was reached. Material puts the live region on a box around the snackbar; Compose for iOS announces a live region only when that node itself has a label, and the box has none. TalkBack on Android already speaks them. #765 solved it for "Privasi & data" only.

## What Changes

- One shared snackbar host, `NearYouSnackbarHost` in `ui/components/`. It draws the Material snackbar with the live region on the message text.
- Every screen that shows a snackbar uses it, "Privasi & data" included. Its own copy of the fix goes away.
- A test stops a screen from using the Material host directly.
- The look, the texts, the four seconds and what TalkBack speaks do not change.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-design-system`: a new requirement for the one snackbar host.

## Impact

- `:mobile:app` common code: the new component and the 12 files that call `SnackbarHost`.
- `docs/11-Engineering-Standards.md`: the host is registered.
- No string, backend, wire, schema, admin or dependency change.
