The test first, seen failing, then the text.

## 1. Texts (spec `admin-data-export-queue`)

- [x] 1.1 `AdminDataExportQueueRouteTest`: the delivered-via cell and the page description name no email; the message after a delivered re-run names the in-app notification only. Then `data-exports.peb`, `data-exports-table.peb` and `AdminDataExportQueueRoute.kt`.

## 2. Docs and mockup board

- [x] 2.1 `docs/07-Operations.md` § Data Export Queue and `dev/mockups/nearyou-admin-mockup.html` frame 16.

## 3. Gates and verification

- [x] 3.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`.
- [x] 3.2 The real admin page in a browser, before and after: a delivered row, and the message after a re-run.
- [x] 3.3 Review; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
