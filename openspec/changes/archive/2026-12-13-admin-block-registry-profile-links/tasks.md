## 0. Preflight

- [x] 0.1 Re-validate #612 against `origin/main` 1f87cc26. Still live: `AdminBlockRegistryRoute.toViewMap` builds `/admin/users?q=` links. `GET /admin/users/{id}` ships (`AdminUserModerationRoute`) and is open to every admin role. No open PR touches the block registry.

## 1. Deep-links

- [x] 1.1 `admin/routes/AdminBlockRegistryRoute.kt`: `blockerUrl` / `blockedUrl` become `/admin/users/<blockerId>` / `/admin/users/<blockedId>`; update the KDoc. The template is unchanged (it renders the view-map URLs).

## 2. Tests (`AdminBlockRegistryRouteTest`)

- [x] 2.1 7.1a: the HTMX fragment links both usernames to `/admin/users/<id>`, contains no `/admin/users?q=`, and following each link with the same session renders that user's profile (`@<username>`).

## 3. Docs

- [x] 3.1 `docs/07-Operations.md` § Block User Registry: usernames deep-link to the per-user profile page.

## 4. Verification

- [x] 4.1 Local gate: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (Gradle turn from the orchestrator).
- [x] 4.2 Local admin E2E on slot C, `main` (SEBELUM) vs this branch (SESUDAH): the Block Registry link targets, and the profile page they open. Evidence goes in the shared notes folder and is never committed.
- [x] 4.3 Staging branch deploy (orchestrator staging slot) + read-only smoke with one smoke-admin login: the Block Registry link target. Waived by the orchestrator: the staging slot covered the sibling #660 branch only, so this change rests on `AdminBlockRegistryRouteTest`, the slot-C E2E and CI, and its staging check is the first `main` deploy after merge.

## 5. Archive

- [x] 5.1 `openspec archive admin-block-registry-profile-links`; then edit the `admin-block-registry` spec Purpose (a delta cannot carry it) to name the profile page instead of the `/admin/users` lookup, keeping "no other PII" true now that the hrefs carry user ids; then `openspec validate admin-block-registry --type spec --strict`.
