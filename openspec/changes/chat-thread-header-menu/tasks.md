## 1. Backend (design D1, D2)

- [ ] 1.1 `personCitySql(personId, viewerId)` as a top-level function in `JdbcUserProfileReader.kt`: the full scalar subquery (`visible_users` lookup, bidirectional `user_blocks` exclusion, effective-private + follows gate, newest `visible_posts` city), both arguments checked against the `?` / `alias.column` shape; `SQL_OTHER` calls `personCitySql("vu.id", "?")` and `readOtherProfile`'s bind indices follow
- [ ] 1.2 `ChatRepository.findMyConversation`: wrap the by-id read with `personCitySql("conv.partner_id", "conv.viewer_id") AS partner_location_city`; `ConversationListRow.partnerLocationCity` (null on the list)
- [ ] 1.3 `PartnerProfileDto.locationCity` (`location_city`, omitted when null) and the route mapping
- [ ] 1.4 Lint: `BlockExclusionJoinRule` / `RawFromPostsRule` pass with no new allowlist entry; `TimelineSelfArmLiteralTest` gains the pin "`personCitySql(` is called only by `JdbcUserProfileReader` and `ChatRepository`", and its `effectivePrivateSql(` pin stays as it is

## 2. Backend tests (database-tagged, one per scenario)

- [ ] 2.1 `ChatThreadPartnerRouteTest`: "The city is the partner's newest visible post's city"
- [ ] 2.2 "No city key without a city" (never posted; NULL and empty `city_name`)
- [ ] 2.3 "A private partner's city shows only to a follower"
- [ ] 2.4 "A block in either direction hides the city but not the conversation" (both directions)
- [ ] 2.5 "A shadow-banned partner has no city"
- [ ] 2.6 "A deleted partner has no city" (`deleted_at` set, a post with a city still in `visible_posts`)
- [ ] 2.7 "The list never carries the city"
- [ ] 2.8 "The chat read and the profile read agree" (all six states)
- [ ] 2.9 "A block hides the city where the profile is gone" (both directions)
- [ ] 2.10 "The by-id read carries the partner city" (all other fields equal the list row)
- [ ] 2.11 The `personCitySql` shape check rejects anything but `?` / `alias.column` (unit test)
- [ ] 2.12 The existing `user-profile-read` location tests and the by-id tests in `ChatListPreviewSearchRouteTest` / `ChatFoundationRouteTest` pass unchanged

## 3. Mobile data layer (design D3)

- [ ] 3.1 `PartnerProfileDto.locationCity` (`location_city`, default null); amend the DTO's comment to name the one-shot profile target and `ProfileRoute` as the only places the partner id goes
- [ ] 3.2 `ChatFlow.loadPartner` + `ThreadPartner` / `ThreadPartnerOutcome`; `ChatRepository` implementation over `getConversation` (diagnostic carries the status only)
- [ ] 3.3 Fakes: `FakeChatFlow` gains a scripted `loadPartner`

## 4. Mobile UI (design D3–D7)

- [ ] 4.1 `ChatThreadViewModel`: route display fields as constructor arguments; private partner id (never kept for a masked partner); one `chrome: StateFlow<ThreadChrome>` (header, `menuMessage`, `openProfileUserId`, only-Laporkan flag, `hasStoredMessage`); partner read on create, `retry()` and after a block, with only `Loaded` writing the header
- [ ] 4.2 Menu actions: block via `BlockSubmitter` (a `Blocked` result sets `SendOutcome.Blocked` and the only-Laporkan flag), report via `ReportSubmitter` (`USER`), result copy per design D4
- [ ] 4.3 `ChatThreadTopBar`: identity from `chrome.header`, the city line (frame 5 `.st` measurements from `dev/scripts/mockup-measure.sh`), the menu button and `DropdownMenu`
- [ ] 4.4 `ChatThreadScreen`: inject `BlockSubmitter` with `koinInject()` beside the other seams; collect `chrome`; composable-local dialog flags; `BlockConfirmDialog`, `ReportDialog(profile_report_reason_title)`, snackbar copy; `onOpenProfile`; the prompt runs on a send AND when `chrome.hasStoredMessage` turns true
- [ ] 4.5 `BackStackExtensions.openProfile(userId)` (pop back to `ProfileRoute(userId)` under the thread, else push); the thread entry in `AppEntryProvider` passes it as `onOpenProfile`
- [ ] 4.6 String `chat_menu_view_profile` = "Lihat profil"

## 5. Mobile tests (one per scenario)

- [ ] 5.1 `ChatRepositoryPartnerTest` (MockEngine): "The partner read maps the by-id body"
- [ ] 5.2 `ChatThreadHeaderTest` (ViewModel): "The header shows the route first, then the server's partner", "A failed read keeps the route identity without a menu, and a refresh retries", "A failed refresh keeps the loaded partner", "A masked partner gets no city and no menu"
- [ ] 5.3 Source scan: "The header never holds the partner id"
- [ ] 5.4 `ChatThreadMenuTest` (ViewModel): "Lihat profil opens the partner's profile", "Blocking from the menu", "A failed or rate-limited block shows its copy", "Reporting the partner from the menu" (four outcomes)
- [ ] 5.5 `PendingReturnDestinationTest` (or a sibling in `screens/routing`): "Lihat profil returns to the profile the thread came from"
- [ ] 5.6 `ChatThreadScreenTest` (Robolectric): "The city line replaces the handle, with no distance", "The menu lists three items for a loaded partner", "No menu button without a loaded partner", "Cancelling the block dialog does nothing", "The top bar follows the header signal", a confirmed block shows the banner, keeps the messages and leaves only "Laporkan"
- [ ] 5.7 Existing message-report tests pass unchanged: "The message report is unchanged"
- [ ] 5.8 Prompt (ViewModel + screen): "Prompt shown once on first send" (existing test), "Prompt shown on opening a thread with a received message", "Prompt shown when the first message arrives live", "Prompt shown on the thread a share opens", "An optimistic row does not trigger it", "Permission denial does not block chat" (existing test)
- [ ] 5.9 The modified thread scenarios keep passing (existing `ChatThread*` tests)

## 6. Docs

- [ ] 6.1 `docs/03`: a "Chat Thread Header" section (city, no distance, menu, after a block); "Block User UX" and "Report UX" name the thread menu; the notification-permission line
- [ ] 6.2 `docs/02` § 5: the thread header shows the partner's city under the profile's rule
- [ ] 6.3 `docs/05`: the by-id read and `partner.location_city`
- [ ] 6.4 `openspec/project.md` spatial rule: a note recording the city exception (operator decision 2026-12-18, STG-9) as the canonical record; `docs/06`: where a person's city appears, pointing to it; the reserved-display-names date 2026-12-20 → 2026-12-18 in `docs/06` and in `openspec/changes/archive/2026-12-20-reserved-display-names/proposal.md`
- [ ] 6.5 Mockup board frame 5: tag the city and the menu as shipped and the distance as left out

## 7. Gates and verification

- [ ] 7.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest` on fresh containers (docs/13 § 5)
- [ ] 7.2 `./gradlew :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 7.3 Local end-to-end with two accounts against a `main` build and this branch, on the Android emulator and the iOS simulator (STG-9 brief): city and handle cases, private / followed, block either way, the menu items, block and report from the menu, "Lihat profil" both ways, prompt on a received message and on a share; dark mode and the largest text size
- [ ] 7.4 Before/after evidence next to mockup frame 5 (`evidence/stg9-chat-frames/`), never committed
- [ ] 7.5 Archive: sync the deltas; refresh the `chat-conversations` and `mobile-chat` Purpose lines
- [ ] 7.6 Staging: no branch deploy in this run (STG-9 brief); the hub checks the by-id read and the thread on staging after the merge
