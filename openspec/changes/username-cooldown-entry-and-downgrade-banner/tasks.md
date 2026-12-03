# Tasks: username-cooldown-entry-and-downgrade-banner

## 1. Backend — self-only `usernameLastChangedAt` (user-profile-read)

- [x] 1.1 `core/data/.../UserProfileReader.kt`: `UserProfileRow.usernameLastChangedAt: Instant?` (self-only, `null` on other reads); KDoc
- [x] 1.2 `JdbcUserProfileReader`: `SQL_SELF` selects `u.username_last_changed_at`; `toRow` maps it on the self path only (`SQL_OTHER` never selects it); KDoc
- [x] 1.3 `UserProfileService` + `UserProfileRoutes.UserProfileResponse`: `usernameLastChangedAt: String?` = `row.usernameLastChangedAt?.toString()`; KDoc
- [x] 1.4 `UserProfileRoutesTest`: `seedUser(usernameLastChangedAt = …)`; self never-changed → key absent; self changed → ISO string parses back to the seeded instant (seed `truncatedTo(MICROS)`); other-user read of a changed target → key absent

## 2. Mobile data — DTO + domain (mobile-profile)

- [x] 2.1 `ProfileApiClient.UserProfileResponse.usernameLastChangedAt: String? = null`; `ProfileFlow.UserProfile.usernameLastChangedAt: Instant? = null`; `ProfileRepository.toDomain` parses fail-soft (`runCatching { Instant.parse(it) }.getOrNull()`); KDoc
- [x] 2.2 `ProfileRepositoryTest`: present → `Instant`, absent → `null`, malformed → `null` (still `Loaded`)

## 3. Mobile — cooldown projection + Settings entry (mobile-premium-username, mobile-settings)

- [x] 3.1 `UsernameUiState.kt`: `USERNAME_CHANGE_COOLDOWN = 30.days` (mirrors `UsernameChangeService.COOLDOWN`) + pure `usernameCooldownDaysRemaining(lastChangedAt, now): Int?` over `cooldownDays`
- [x] 3.2 New `screens/settings/SettingsUsernameEntryViewModel.kt`: `UsernameEntryState` (`Open` / `Cooldown(days)` / `Retained(username)`), pure `usernameEntryState(profile, effectivePremium, now)`, the VM (nullable `ProfileFlow` / `SelfUserIdProvider`, an `effectivePremium: StateFlow<Boolean>` input, injected `now`, init read + single-flight `refresh()`, failed read keeps state), ONE `combine(...).stateIn(WhileSubscribed)` `StateFlow`
- [x] 3.3 `SettingsComponents.SettingsRow`: `enabled: Boolean = true` → `clickable(enabled)`, muted title/icon/chevron (0.38), subtitle unmuted; fix the KDoc's phantom `iconTint`/`enabled` mention
- [x] 3.4 `SettingsScreen`: resolve `ProfileFlow` / `SelfUserIdProvider` via `getOrNull`, host the VM over `SettingsViewModel.hideDistancePremium` (billing-retry, design D3), forward `ON_RESUME` to `refresh()`; `Retained` → `UsernameRetainedBanner` in the top banner slot (hidden while `premiumActivating`); `Cooldown` → row subtitle `username_cooldown_countdown` + `enabled = false`; refresh the AKUN comment + screen KDoc
- [x] 3.5 `strings.xml`: `username_retained_banner` ("Username @%1$s tetap milikmu. Untuk mengubahnya lagi, aktifkan Premium."); refresh the `mobile-premium-username` comment block (the proactive countdown + banner now ship)

## 4. Mobile — username gate retained copy (mobile-premium-username)

- [x] 4.1 `UsernameCustomizationViewModel`: record `customized = profile.usernameLastChangedAt != null` from the on-entry self read
- [x] 4.2 `UsernameUiState` / `usernameUiState(...)`: carry `usernameCustomized`
- [x] 4.3 `UsernameCustomizationScreen.PremiumGate`: body = activating ? `premium_activating_body` : customized ? `username_retained_banner(currentUsername)` : `username_premium_gate_body`
- [x] 4.4 Found-while: refresh the stale "pushed unconditionally" comments in `AppEntryProvider.kt` (Settings + username entries), `UsernameCustomizationScreen.kt` and `UsernameCustomizationViewModel.kt` KDoc

## 5. Tests (one per spec'd scenario)

- [x] 5.1 commonTest `SettingsUsernameEntryViewModelTest`: projection matrix (Premium 16 days → `Cooldown(14)`; 29d 1h → `Cooldown(1)`; exactly 30 d → `Open`; null → `Open`; Free + changed → `Retained`; Free + null → `Open`; billing-retry via `effectivePremium` → `Cooldown` / no `Retained`); VM: the effective-Premium flag re-projects with no second read; VM: `NetworkError` → `Open`, unbound deps → `Open` with no read, missing self id → `Open`, a failed re-read keeps the last state, a resume during the in-flight init read issues no second read, a later resume re-reads into `Cooldown`
- [x] 5.2 commonTest `UsernameUiStateTest` + `UsernameCustomizationViewModelTest`: `usernameCustomized` carried through the projection; the VM records it from the self read (true / false / read failure → false)
- [x] 5.3 Robolectric `SettingsScreenTest`: cooldown row disabled + countdown + no push; retained banner + row still pushes; Free never-customized → no banner; banner hidden with a confirmed purchase; billing-retry (hide-distance `premium = true`) → cooldown row, no banner; `NetworkError` read → default row pushes; the existing unconditional-push test renamed to the outside-cooldown case
- [x] 5.4 Robolectric `UsernameCustomizationScreenTest`: customized Free self read → retained copy, not the generic body, CTA fires `onActivatePremium`; a customized buyer in the lag window → the activating notice, not the retained copy; `UsernameScreenTestFixtures.selfProfile(usernameLastChangedAt = …)`
- [x] 5.5 iOS: the new commonTest (kotlin.test) suites run on Kotlin/Native via `:mobile:app:iosSimulatorArm64Test` (`Instant.parse` + the projection on Native)

## 6. Docs

- [x] 6.1 docs/03 § Customization Screen note + § Cooldown Messaging: the proactive entry state ships (#333); "Username on downgrade": the banner renders at the top of Settings and as the username gate body (#335)
- [x] 6.2 Mockup board frame-16 caption: name the disabled-cooldown row state and the retained banner (no new frame)

## 7. Verification + delivery

- [x] 7.1 Gates: `./gradlew ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` (backend on a throwaway PostGIS container) + `:mobile:app:ktlintCheck :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:iosSimulatorArm64Test`
- [x] 7.2 verify-loop: Android emulator + iOS simulator screenshots of the Settings cooldown row, the retained banner, and the retained gate copy (dark + light where cheap) → PR body. Android: cooldown + banner in light and dark, gate dark. iOS: cooldown + banner dark. The iOS gate was not captured (simulator tap permission unanswered); it is the same commonMain composable and string as the iOS banner. Pre-existing frame-16 parity gaps found on the way → #614
- [ ] 7.3 Staging smoke of the self read carrying `usernameLastChangedAt` (docs/11 § 5.4) — operator-gated: minting a staging JWT needs the staging RSA key (credential materialization, not agent-run). Exact commands are in the PR body's post-merge checklist (PR #591 precedent)
- [x] 7.4 Sub-agent review: general + security-and-invariant lenses (the change edits the allowlisted raw-`users` own-content query and adds a self-only field whose risk is a cross-user leak — "unsure = touched"), one wave of two; apply findings; PR body `Review findings applied:` line
- [x] 7.5 Archive: sync specs, then hand-edit the stale Purpose sentences (no delta can touch a Purpose): `mobile-premium-username` (drop "with zero backend work", "tracked as follow-ups" for #333/#335, "Settings pushes the route unconditionally", "reactive-only cooldown via `Retry-After`"); `user-profile-read` (name the self-only `usernameLastChangedAt` beside the effective-private flag); `premium-username-customization` (the mobile UI and admin oversight have shipped, not "separate follow-on capabilities"). TBD-Purpose grep
- [x] 7.6 Review round 2 (this session; the round-1 counts from the original session were not recorded): security-and-invariant + OpenSpec + test-coverage + general lenses, two waves of two. Applied: the `mobile-settings` `purchaseConfirmed` sentence now names the banner (blocking), the behind-clock skew wording in the spec + design, the `mobile-premium-entitlement` surfaces-table MODIFIED delta, the `premium-username-customization` RENAMED (drop "mobile UI … deferred"), the docs/03 § Entry Point sub-bullets, a resume tick so the countdown re-samples `now`, 5 new tests (clock re-sample, failed-read count, Settings ON_RESUME wiring, Premium past the cooldown, the downgrade-race gate copy), the docs/11 § 2.2 sibling-ViewModel `StateFlow` input registration, the `NavKeys.kt` KDoc, the docs/03 Akun section name, and the D3 billing-retry Non-Goal
