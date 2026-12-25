## Why

Two small defects on `main`, both found while checking earlier changes:

- On the three Beranda feeds the round "Posting" button covers the right end of a snackbar, for example "Laporan terkirim. Tim moderasi akan meninjau." after a report (seen while checking #776). A longer text or a larger font runs under the button.
- When "Edit postingan" is closed while a slow save is on its way, the post page can read the post before that save is done. It then shows the old text until it is opened again or comes back to the front (the known limit of #781).

## What Changes

- A snackbar on a Beranda feed stands above the composer button. Without that button (tablet, profile) nothing changes.
- The post page follows a save that ends later: it shows the saved text at once and reads the post again for "Diedit". A read that overlaps the save no longer brings the old text back.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mobile-home-tab-host`: where a feed's snackbar stands.
- `mobile-post-editing`: post detail follows a save that ends after the editor was closed.

## Impact

- `:mobile:app` common code: `TimelineActionsOverlay.kt`, `HomeScreen.kt`, `PostDetailViewModel.kt`.
- No string, route, backend, wire, schema or dependency change. No admin surface. No operator task.
