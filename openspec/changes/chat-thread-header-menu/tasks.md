## 1. Backend (design D1, D2)

- [ ] 1.1 Move the city expression of `JdbcUserProfileReader.SQL_OTHER` into `personCitySql(person, viewer)` in the `user` package, with the identifier / `?` shape check; the profile read keeps its bind order
- [ ] 1.2 `ChatRepository.findMyConversation`: wrap the by-id read with the partner city subquery (`visible_users` + bidirectional `user_blocks` exclusion + `personCitySql`); `ConversationListRow.partnerLocationCity` (null on the list)
- [ ] 1.3 `PartnerProfileDto.locationCity` (`location_city`, omitted when null) and the route mapping
- [ ] 1.4 Lint: the new SQL passes `BlockExclusionJoinRule` / `RawFromPostsRule` without a new allowlist entry, or the entry names this change

## 2. Backend tests (database-tagged, one per scenario)

- [ ] 2.1 `ChatThreadPartnerRouteTest`: "The city is the partner's newest visible post's city"
- [ ] 2.2 "No city key without a city" (never posted; NULL and empty `city_name`)
- [ ] 2.3 "A private partner's city shows only to a follower"
- [ ] 2.4 "A block in either direction hides the city but not the conversation" (both directions)
- [ ] 2.5 "A shadow-banned partner has no city"
- [ ] 2.6 "The list never carries the city"
- [ ] 2.7 "The chat read and the profile read agree" (three states)
- [ ] 2.8 "The by-id read carries the partner city" (all other fields equal the list row)
- [ ] 2.9 The existing `user-profile-read` location tests and the by-id tests in `ChatListPreviewSearchRouteTest` / `ChatFoundationRouteTest` pass unchanged

## 3. Mobile data layer (design D3)

- [ ] 3.1 `PartnerProfileDto.locationCity` (`location_city`, default null)
- [ ] 3.2 `ChatFlow.loadPartner` + `ThreadPartner` / `ThreadPartnerOutcome`; `ChatRepository` implementation over `getConversation` (diagnostic carries the status only)
- [ ] 3.3 Fakes: `FakeChatFlow` gains a scripted `loadPartner`

## 4. Mobile UI (design D3–D6)

- [ ] 4.1 `ChatThreadViewModel`: private partner id, `header`, partner read on create / `retry()` / after a block
- [ ] 4.2 Menu one-shots: `openProfileUserId`, `menuMessage`, block dialog and user-report dialog state; block via `BlockSubmitter`, report via `ReportSubmitter` (`USER`); `blockedHere` feeds the send bar
- [ ] 4.3 `hasStoredMessage` (REST or realtime holds a message)
- [ ] 4.4 `ChatThreadTopBar`: identity from `header`, the city line (frame 5 `.st` measurements from `dev/scripts/mockup-measure.sh`), the menu button and `DropdownMenu`
- [ ] 4.5 `ChatThreadScreen`: collect `header` / menu signals; `BlockConfirmDialog`, `ReportDialog(profile_report_reason_title)`, snackbar copy; `onOpenProfile`; the prompt runs on a send AND on `hasStoredMessage`
- [ ] 4.6 `AppEntryProvider`: the thread entry pushes `ProfileRoute(id)` on `onOpenProfile`
- [ ] 4.7 Koin: the thread ViewModel gets `BlockSubmitter`
- [ ] 4.8 String `chat_menu_view_profile` = "Lihat profil"

## 5. Mobile tests (one per scenario)

- [ ] 5.1 `ChatRepositoryPartnerTest` (MockEngine): "The partner read maps the by-id body"
- [ ] 5.2 `ChatThreadHeaderTest` (ViewModel): "The header shows the route first, then the server's partner", "A failed read keeps the route identity without a menu, and a refresh retries", "A masked partner gets no city and no menu"
- [ ] 5.3 Source scan: "The header never holds the partner id" (`ThreadHeader` and `ChatThreadRoute` declare no user id)
- [ ] 5.4 `ChatThreadMenuTest` (ViewModel): "Lihat profil opens the partner's profile", "Blocking from the menu", "A failed or rate-limited block shows its copy", "Reporting the partner from the menu" (four outcomes)
- [ ] 5.5 `ChatThreadScreenTest` (Robolectric): "The city line replaces the handle, with no distance", "The menu lists three items for a loaded partner", "No menu button without a loaded partner", "Cancelling the block dialog does nothing", "The top bar follows the header signal", block confirm shows the banner and keeps the messages
- [ ] 5.6 Existing message-report tests pass unchanged: "The message report is unchanged"
- [ ] 5.7 Prompt (ViewModel + screen): "Prompt shown once on first send" (existing test), "Prompt shown on opening a thread with a received message", "Prompt shown when the first message arrives live", "Prompt shown on the thread a share opens", "An optimistic row does not trigger it", "Permission denial does not block chat" (existing test)
- [ ] 5.8 The modified thread scenarios keep passing (existing `ChatThread*` tests)

## 6. Docs

- [ ] 6.1 `docs/03`: a "Chat Thread Header" section (city, no distance, menu, after a block); "Block User UX" and "Report UX" name the thread menu; the notification-permission line
- [ ] 6.2 `docs/02` § 5: the thread header shows the partner's city under the profile's rule (the location exception)
- [ ] 6.3 `docs/05`: the by-id read and `partner.location_city`
- [ ] 6.4 `docs/06`: where a person's city appears and the exception (operator decision 2026-12-18); the reserved-display-names date 2026-12-20 → 2026-12-18; same fix in `openspec/changes/archive/2026-12-20-reserved-display-names/proposal.md`
- [ ] 6.5 Mockup board frame 5: tag the city and the menu as shipped and the distance as left out

## 7. Gates and verification

- [ ] 7.1 `./gradlew ktlintCheck :mobile:app:ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test :mobile:app:testDevDebugUnitTest :mobile:app:testDevReleaseUnitTest :mobile:app:testStagingDebugUnitTest` on fresh containers (docs/13 § 5)
- [ ] 7.2 `./gradlew :mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64`
- [ ] 7.3 Local end-to-end with two accounts against a `main` build and this branch, Android emulator and iOS simulator: city and handle cases, private / followed, block either way, menu items, block from the menu, report from the menu, prompt on a received message and on a share; dark mode and the largest text size
- [ ] 7.4 Before/after evidence next to mockup frame 5 (`evidence/stg9-chat-frames/`), never committed
- [ ] 7.5 Archive: sync the deltas; refresh the `chat-conversations` and `mobile-chat` Purpose lines
