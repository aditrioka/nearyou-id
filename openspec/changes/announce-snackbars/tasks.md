## 1. Shared host (spec `mobile-design-system`, design D1 to D3)

- [ ] 1.1 `NearYouSnackbarHostTest`: the text node is a polite live region; same pixels as Material's default; action and close button work. Added to the Release exclude. Then `NearYouSnackbarHost.kt`.
- [ ] 1.2 `SnackbarHostSourceGuardTest`, red on the current screens. Then move the 12 files that call `SnackbarHost`.
- [ ] 1.3 Break it on purpose once: without the live region on the text, the first test fails.

## 2. Docs

- [ ] 2.1 `docs/11-Engineering-Standards.md`: register the host.

## 3. Gates and verification

- [ ] 3.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test`, the mobile unit test variants.
- [ ] 3.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.
- [ ] 3.3 Android emulator with TalkBack: a message is spoken once, on the settings page and on a page that used Material's default; before and after look the same.
- [ ] 3.4 One general review pass; `openspec validate --strict`; archive with the TBD-Purpose grep empty.
