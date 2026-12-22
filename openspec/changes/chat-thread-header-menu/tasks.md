## 1. Backend (design D1, D2)

- [x] 1.1 `personCitySql(personId, viewerId)` as a top-level function in `JdbcUserProfileReader.kt`: the full scalar subquery (`visible_users` lookup, bidirectional `user_blocks` exclusion, effective-private + follows gate, newest `visible_posts` city), both arguments checked against the `?` / `alias.column` shape; `SQL_OTHER` calls `personCitySql("vu.id", "?")` and `readOtherProfile`'s bind indices follow
- [x] 1.2 `ChatRepository.findMyConversation`: wrap the by-id read with `personCitySql("conv.partner_id", "conv.viewer_id") AS partner_location_city`; `ConversationListRow.partnerLocationCity` (null on the list)
- [x] 1.3 `PartnerProfileDto.locationCity` (`location_city`, omitted when null) and the route mapping
- [x] 1.4 Lint: `BlockExclusionJoinRule` / `RawFromPostsRule` pass with no new allowlist entry; `TimelineSelfArmLiteralTest` gains the pin "`personCitySql(` is called only by `JdbcUserProfileReader` and `ChatRepository`", and its `effectivePrivateSql(` pin stays as it is

## 2. Backend tests (database-tagged, one per scenario)

- [x] 2.1 `ChatThreadPartnerRouteTest` (reuse the ocean-point `seedPost` and `finally` cleanup of `UserProfileRoutesTest`, `autoClose` the pool): "The city is the partner's newest visible post's city", plus a `created_at` tie (the higher id in Postgres's unsigned uuid order wins) and a newer auto-hidden post that is skipped
- [x] 2.2 "No city key without a city" (never posted; NULL and empty `city_name`)
- [x] 2.3 "A private partner's city shows only to a follower"
- [x] 2.4 "A block in either direction hides the city but not the conversation" (both directions)
- [x] 2.5 "A shadow-banned partner has no city"
- [x] 2.6 "A deleted partner has no city" (`deleted_at` set; assert first that the post is still in `visible_posts`, so the test cannot pass vacuously)
- [x] 2.7 "The list never carries the city"
- [x] 2.8 "The chat read and the profile read agree" (all six states)
- [x] 2.9 "A block hides the city where the profile is gone" (both directions)
- [x] 2.10 "The by-id read carries the partner city" (all other fields equal the list row)
- [x] 2.11 The `personCitySql` shape check rejects anything but `?` / `alias.column` (unit test)
- [x] 2.12 The existing `user-profile-read` location tests and the by-id tests in `ChatListPreviewSearchRouteTest` / `ChatFoundationRouteTest` pass unchanged

## 3. Mobile data layer (design D3)

- [x] 3.1 `PartnerProfileDto.locationCity` (`location_city`, default null); amend the DTO's comment to name the one-shot profile target and `ProfileRoute` as the only places the partner id goes
- [x] 3.2 `ChatFlow.loadPartner` + `ThreadPartner` / `ThreadPartnerOutcome`; `ChatRepository` implementation over `getConversation` (diagnostic carries the status only)
- [x] 3.3 Fakes: `FakeChatFlow` gains `partnerOutcomes` (a queue), `loadPartnerCount` and `partnerGates` (one gate per call, so two reads can be released in any order), mirroring `historyOutcomes` / `historyGate`; `FakeBlockSubmitter` gains a gate

## 4. Mobile UI (design D3–D7)

- [x] 4.1 `ChatThreadViewModel`: route display fields as constructor arguments; private partner id (never kept for a masked partner); one `chrome: StateFlow<ThreadChrome>` (header, `menuMessage`, `openProfileUserId`, only-Laporkan flag, `hasStoredMessage`); partner read on create, `retry()` and after a block, latest read wins (cancel the job in flight), only `Loaded` of an unmasked partner writing the header
- [x] 4.2 Menu actions: block via `BlockSubmitter` with an in-flight guard (a `Blocked` result sets `SendOutcome.Blocked`, drops the city and sets the only-Laporkan flag), report via `ReportSubmitter` (`USER`), result copy per design D4; with no partner id every action is a no-op
- [x] 4.3 `ChatThreadTopBar`: identity from `chrome.header`, the city line (frame 5 `.st` measurements from `dev/scripts/mockup-measure.sh`), the menu button and `DropdownMenu`
- [x] 4.4 `ChatThreadScreen`: inject `BlockSubmitter` with `koinInject()` beside the other seams; collect `chrome`; composable-local dialog flags; `BlockConfirmDialog`, `ReportDialog(profile_report_reason_title)`, snackbar copy; `onOpenProfile`; the prompt runs on a send AND when `chrome.hasStoredMessage` turns true
- [x] 4.5 `BackStackExtensions.openProfile(userId)` (pop back to `ProfileRoute(userId)` under the thread, else push); the thread entry in `AppEntryProvider` passes it as `onOpenProfile`
- [x] 4.6 String `chat_menu_view_profile` = "Lihat profil"

## 5. Mobile tests (one per scenario)

Test names in commonTest and iosTest compile for Kotlin/Native: camelCase or plain words, no commas, parentheses or `#`.

- [x] 5.1 `ChatRepositoryPartnerTest` (MockEngine): "The partner read maps the by-id body", plus a `200` with body `{}` → `Unavailable`
- [x] 5.2 `ChatThreadHeaderMenuTest` (ViewModel, one file with 5.4; `partnerGates` to observe the first state): "The header shows the route first, then the server's partner", "A failed read keeps the route identity without a menu, and a refresh retries", "A failed refresh keeps the loaded partner", "An older read cannot overwrite a newer one" (two gated reads released in reverse order), "A masked partner gets no city and no menu"
- [x] 5.3 Source scan: "The header never holds the partner id"
- [x] 5.4 `ChatThreadHeaderMenuTest` (ViewModel): the one-shot `openProfileUserId` is set and cleared, "Blocking from the menu" (city gone even when the re-read fails), "A second block while one is in flight is not sent" (gated `FakeBlockSubmitter`, one call), "A failed or rate-limited block shows its copy", "Reporting the partner from the menu" (four outcomes)
- [x] 5.5 `screens/routing/OpenProfileTest`: "Lihat profil returns to the profile the thread came from"
- [x] 5.6 `ChatThreadScreenTest` (Robolectric): "The city line replaces the handle, with no distance", "The menu lists three items for a loaded partner", "No menu button without a loaded partner", "Cancelling the block dialog does nothing", "The top bar follows the header signal", a confirmed block shows the banner, keeps the messages and leaves only "Laporkan"; the menu report shows `profile_report_reason_title` and sends `USER` + the partner id, while a long-pressed message still reports as `CHAT_MESSAGE` with `report_title_chat_message`
- [x] 5.7 Host test under `TestNavHost(ChatThreadRoute)` (as `ConversationPickerScreenTest`): "Lihat profil opens the partner's profile" — menu → "Lihat profil" → the top entry is `ProfileRoute(P)`; pop back, `waitForIdle`, and still one push
- [x] 5.8 Existing message-report tests pass unchanged: "The message report is unchanged"
- [x] 5.9 Prompt: "Prompt shown once on first send" (existing test), "Prompt shown on opening a thread with a received message" and "Prompt shown when the first message arrives live" (screen), "Prompt shown on the thread a share opens" (in `ConversationPickerScreenTest` under the real host, `NOT_DETERMINED`, history holding the viewer's own shared-post message), "An optimistic row does not trigger it" (ViewModel), "Permission denial does not block chat" (existing test)
- [x] 5.10 Every test that composes the thread binds `BlockSubmitter`: `ChatThreadScreenTest`'s `installKoin`, the host tests in `ConversationListScreenTest`, `NewMessageScreenTest` and `ConversationPickerScreenTest`; `ChatReportKoinResolutionTest` resolves `BlockSubmitter`; the existing `ChatThread*` tests keep passing (the modified thread scenarios)
- [x] 5.11 Any new Robolectric `*ScreenTest` class is added to the Release-variant exclude list in `mobile/app/build.gradle.kts`

## 6. Docs

- [x] 6.1 `docs/03`: a "Chat Thread Header" section (city, no distance, menu, after a block); "Block User UX" and "Report UX" name the thread menu; the notification-permission line
- [x] 6.2 `docs/02` § 5: the thread header shows the partner's city under the profile's rule
- [x] 6.3 `docs/05`: the by-id read and `partner.location_city`
- [x] 6.4 `openspec/project.md` § Key Architectural Decisions, "Coordinate fuzzing": a note recording the city exception (operator decision 2026-12-18, STG-9) as the canonical record; `docs/06`: where a person's city appears, pointing to it; the reserved-display-names date 2026-12-20 → 2026-12-18 in `docs/06` and in `openspec/changes/archive/2026-12-20-reserved-display-names/proposal.md`
- [x] 6.5 Mockup board frame 5: tag the city and the menu as shipped and the distance as left out

## 7. Gates and verification

- [x] 7.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest :mobile:app:compileProductionReleaseKotlinAndroid` on fresh containers with the docs/13 § 5 environment (`DB_USER=main_app`, `DB_MIGRATOR_USER=postgres`, `DB_URL`, `REDIS_URL`)
- [x] 7.2 `./gradlew :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [x] 7.3 Local end-to-end against a `main` build and this branch, on the Android emulator and the iOS simulator (STG-9 brief), signed in as one seeded account with the partners driven by seed data and API calls: city and handle cases (a city, never posted, private and not followed), the menu items, report and block from the menu, "Lihat profil" from the thread, the prompt on a received message (Android only: iOS asks at sign-in, see `docs/03` § Notification Permission), dark mode and the largest text size. API checks against the branch backend (8/8): the by-id read, the list without a city, a block by the partner (the thread still opens, no city) and the unblock. Not run on a device, covered by tests only: private and followed, and a block in either direction (`ChatThreadPartnerRouteTest`; the app renders that read like any partner without a city), "Lihat profil" from the profile side (`OpenProfileTest`), and the prompt on a share and on a message arriving live (Robolectric)
- [x] 7.4 Before/after evidence next to mockup frame 5 (`evidence/stg9-chat-frames/`), never committed
- [ ] 7.5 Archive: sync the deltas; move the renamed "First-message notification-permission prompt" back to its old place in `mobile-chat/spec.md` (the sync appends it at the end); refresh the `chat-conversations` and `mobile-chat` Purpose lines
- [ ] 7.6 Staging: no branch deploy in this run (STG-9 brief); the hub checks the by-id read and the thread on staging after the merge
