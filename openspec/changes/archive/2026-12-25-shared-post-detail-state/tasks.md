Order: the test first, seen failing, then the code.

## 1. The read's values (spec `mobile-post-detail`, design D1)

- [x] 1.1 `PostEditRepositoryTest`: `liked_by_viewer`, `like_count`, `reply_count` and `imageUrl` arrive; missing keys are null. Then `SinglePostDto`, `PostRefreshOutcome.Loaded` and the mapping.

## 2. Post detail (specs `mobile-post-detail`, `mobile-chat-embedded-posts`, `mobile-search`, design D2 to D5)

- [x] 2.1 `PostDetailViewModelTest`: a post opened without a like count takes all four values; a failed or older answer keeps what is shown.
- [x] 2.2 `PostDetailViewModelTest`: a tap before the answer, a tap while the read runs, a failed tap, a like that comes from a feed card, an answer that arrives while a failing tap is on its way, and the separate like count that only fills in a missing number.
- [x] 2.3 `PostDetailViewModelTest`: a reply sent, a reply deleted and a failed delete while the read runs; a read that starts while a reply or a second delete is on its way; the next read brings the server's count.
- [x] 2.4 `PostDetailScreenTest`: opened with the chat card's defaults, the screen shows the filled heart, "3 balasan" and the image after the read.
- [x] 2.5 The code in `PostDetailViewModel`, `PostDetailUiState` and `PostDetailScreen`; the wrong comments in `AppEntryProvider.kt` and `NavKeys.kt`.

## 3. Gates

- [x] 3.1 `ktlintCheck detekt :backend:ktor:test :lint:detekt-rules:test` and the three mobile unit test variants.
- [x] 3.2 `:mobile:app:iosSimulatorArm64Test :mobile:app:linkDebugFrameworkIosSimulatorArm64` on a Mac.

## 4. Verification

- [x] 4.1 Emulator with a local backend and invented accounts: a liked post with an image and replies, opened from its chat card; a tap on the heart; the same post from Beranda, Cari and a notification.
- [x] 4.2 Independent review of the diff, findings applied.
