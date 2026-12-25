## Why

The admin panel tells an operator that a delivered data export was also sent by email. It was not. The server stores no email address for a user (`users.email` is never filled; the only write sets it to `NULL`), so `DataExportWorker` skips that step every time (`event=data_export_email_skipped reason=no_email`). An operator who answers "where is my export?" with "look in your inbox" sends the user to the wrong place.

#780 corrected the same promise in the app and the docs, and named this panel as left over.

## What Changes

Three texts on `GET /admin/data-exports` stop naming email:

- the page description;
- the "Delivered via" cell of a `DELIVERED` row;
- the message after a re-run that delivered.

The worker keeps its email step. It starts to work on the day an address is stored, and the texts change with it then.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `admin-data-export-queue`: the delivered-via cell shows the in-app notification only, and no text of the page names email as a delivery channel.
- `account-data-export`: the scenario that ends with "one delivery email was sent" names its missing condition, a stored email address. The behaviour does not change.

## Impact

- Backend: `data-exports.peb`, `data-exports-table.peb`, `AdminDataExportQueueRoute.kt` (one string). No schema, route, or query change.
- Docs: `docs/07-Operations.md` § Data Export Queue; admin mockup board frame 16.
- Mobile: none, #780 did that side.
