## MODIFIED Requirements

### Requirement: Reuse existing Compose Multiplatform material3 pin; remove moko-resources pin

[`gradle/libs.versions.toml`](../../../../gradle/libs.versions.toml) SHALL pin Material 3 only from the Compose Multiplatform stream (`org.jetbrains.compose.material3:material3`): one `material3` version for iOS and common code, and `androidHold-material3` for as long as Android is held on an older Compose (`docs/11-Engineering-Standards.md` § 1). `docs/09-Versions.md` records the versions and why they move; this requirement names none. The repository SHALL REMOVE the `moko-resources` version pin + library entries + plugin entry that Mobile #2 added (per Mobile #2 `shared-resources-moko-bootstrap` design.md Decision-1-equivalent). The `compose-components-resources` library entry (versioned by the `composeMultiplatform` version variable) is the actively-wired resources library — no new top-level version pin is introduced (the version is inherited from the existing `composeMultiplatform` variable).

#### Scenario: Material 3 comes from the Compose Multiplatform stream

- **WHEN** inspecting `gradle/libs.versions.toml`
- **THEN** the `[versions]` section contains one `material3` entry and at most the `androidHold-material3` entry besides it, both used for `org.jetbrains.compose.material3:material3` AND no `material3-jetpack` / `material3-android` / similar Jetpack-stream variant entry exists

#### Scenario: moko-resources entries are removed from libs.versions.toml

- **WHEN** inspecting `gradle/libs.versions.toml`
- **THEN** the `[versions]` section contains NO `moko-resources` entry, the `[libraries]` section contains NO `moko-resources` or `moko-resources-compose` entries, and the `[plugins]` section contains NO `mokoResources` entry

#### Scenario: compose-components-resources entry is preserved (unchanged shape, now actively wired)

- **WHEN** inspecting `gradle/libs.versions.toml`
- **THEN** the `[libraries]` section contains `compose-components-resources = { module = "org.jetbrains.compose.components:components-resources", version.ref = "composeMultiplatform" }` — same shape as Mobile #2 left it, but the catalog accessor is now referenced from `:shared:resources/build.gradle.kts` (no longer dormant)

#### Scenario: Version Pinning Decisions Log records the swap

- **WHEN** inspecting `docs/09-Versions.md` § Version Decisions table
- **THEN** the table contains an entry documenting the moko-resources → CMP Resources swap on date 2026-05-28+, citing PR [#118](https://github.com/aditrioka/nearyou-id/pull/118)'s pre-implementation library re-check rule as the trigger; the previous Moko Resources row from Mobile #2 is either AMENDED with a "SUPERSEDED 2026-05-28" note OR removed, with the new swap row supplying the historical context either way
