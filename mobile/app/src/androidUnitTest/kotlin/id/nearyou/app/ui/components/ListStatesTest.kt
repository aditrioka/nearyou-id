package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Render coverage of the shared `ui/components` **list-state kit** (audit 05-#11 list-state half) — the
 * canonical non-`Content` list states every timeline feed + the notifications inbox consume after the
 * extraction. Each state wraps its content in a single-item scrollable carrying the host's `testTag` so a
 * `PullToRefreshBox` recognizes the pull gesture from it; this suite pins that the tag is present in every
 * state, the hoisted copy renders, and the error-state retry fires its callback. The per-screen behaviours
 * (which copy maps to which outcome, the skeleton-on-timelines-only split) stay covered by the screen
 * suites; this asserts the extracted primitives directly. The read-limit states (soft banner, hard state)
 * are composed with no Koin started, so they pass `premiumActivating` explicitly: both the Free CTA and
 * the webhook-lag activating notice (#516 / #517).
 *
 * `@Suppress("DEPRECATION")`: keeps the v1 `runComposeUiTest` API the sibling component/screen tests use
 * — migrating to v2 is the tracked follow-up per docs/11 § 2.7, not drive-by churn.
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class ListStatesTest {
    private companion object {
        const val TAG = "kitListTag"

        // Canonical copy (byte-identical to shared/resources strings.xml) — ListErrorState bakes these in.
        const val ERROR_NETWORK = "Tidak bisa terhubung. Periksa koneksi internet kamu."
        const val RETRY = "Coba lagi"

        // …and the read-limit states bake these in (#516 / #517).
        const val LIMIT_SOFT = "Kamu lagi aktif-aktifnya! Premium membuka akses baca tanpa batas."
        const val LIMIT_HARD = "Kamu sudah mencapai batas baca untuk jam ini. Coba lagi sebentar lagi ya."
        const val ACTIVATE = "Aktifkan Premium"
        const val ACTIVATING = "Pembelianmu berhasil dan Premium sedang diaktifkan. Coba lagi sebentar lagi ya."
    }

    @Test
    fun scrollableState_rendersContent_andCarriesTheTag() {
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    ListScrollableState(testTag = TAG) { Text("WRAPPED_CONTENT") }
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText("WRAPPED_CONTENT").assertExists()
        }
    }

    @Test
    fun loadingState_showsMessage_underTheTag_withSkeleton() {
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    ListLoadingState(message = "MEMUAT_KIT", testTag = TAG, showSkeleton = true)
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText("MEMUAT_KIT").assertExists()
        }
    }

    @Test
    fun loadingState_withoutSkeleton_stillShowsMessage_underTheTag() {
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    ListLoadingState(message = "MEMUAT_NO_SKELETON", testTag = TAG)
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText("MEMUAT_NO_SKELETON").assertExists()
        }
    }

    @Test
    fun centeredMessageState_showsMessage_underTheTag() {
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    ListCenteredMessageState(message = "PESAN_TENGAH", testTag = TAG)
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText("PESAN_TENGAH").assertExists()
        }
    }

    @Test
    fun errorState_showsNetworkCopyAndRetry_underTheTag_andRetryFires() {
        var retries = 0
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    ListErrorState(onRetry = { retries++ }, testTag = TAG)
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText(ERROR_NETWORK).assertExists()
            onNodeWithText(RETRY).performClick()
            waitForIdle()
            assertEquals(1, retries, "the retry control fires the hoisted onRetry exactly once")
        }
    }

    // mobile-design-system § "The first sentence is the title": drawn as two, read as one.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun message_isOneTextForAScreenReader_andItsFirstSentenceIsTheTitle() =
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    Column {
                        ListMessageContent(message = "Judul. Isi satu. Isi dua.", modifier = Modifier.testTag("two"))
                        ListMessageContent(message = "Judul.", modifier = Modifier.testTag("one"))
                        ListMessageContent(message = "Isi satu.", title = "Judul sendiri")
                    }
                }
            }
            for (text in listOf(
                "Judul. Isi satu. Isi dua.",
                "Judul.",
                "Judul sendiri",
                "Isi satu.",
            )) onNodeWithText(text).assertIsDisplayed()
            val height = { tag: String -> onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.bottom - it.top } }
            assertEquals(28f, (height("two") - height("one")).value, 1f, "8 dp and one line of text below the title")
        }

    // mobile-design-system § "A state scrolls when it does not fit".
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aStateIsCentered_andScrollsWhenItDoesNotFit() {
        var retries = 0
        runComposeUiTest {
            var fontScale by mutableStateOf(1f)
            var height by mutableStateOf(460.dp)
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                    NearYouTheme {
                        Box(Modifier.height(height).testTag("space")) { ListErrorState(onRetry = { retries++ }, testTag = TAG) }
                    }
                }
            }
            val space = onNodeWithTag("space").getUnclippedBoundsInRoot()
            val button = onNodeWithText(RETRY).getUnclippedBoundsInRoot()
            val copy = onNodeWithText(ERROR_NETWORK).getUnclippedBoundsInRoot()
            // Above the copy: 20 dp and the rings of 152 dp.
            assertEquals((copy.top - 172.dp - space.top).value, (space.bottom - button.bottom).value, 1f, "centered")

            fontScale = 2f
            height = 300.dp
            waitForIdle()
            onNodeWithText(RETRY).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(1, retries)
        }
    }

    // mobile-design-system § "Posts load as rows without a spinner".
    @Test
    @Config(qualifiers = "w411dp-h914dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun greyRows_areOneElementInProgress_andAsHighAsPosts() {
        for (scale in listOf(1f, 2f)) {
            runComposeUiTest {
                val posts =
                    listOf(3, 2, 4, 2, 3).map { lines ->
                        PostCardModel(
                            id = "p",
                            authorUsername = "raka",
                            authorDisplayName = "Raka",
                            content = List(lines) { "Baris" }.joinToString("\n"),
                            cityName = "Jakarta",
                            distanceM = null,
                            createdAt = "2026-01-01T00:00:00Z",
                            likedByViewer = false,
                            replyCount = 0,
                        )
                    }
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                        NearYouTheme {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                Column(Modifier.testTag("posts")) { posts.forEach { PostCard(it, {}, {}, {}, {}) } }
                                ListLoadingContent(message = "MEMUAT", showSkeleton = true, modifier = Modifier.testTag("rows"))
                            }
                        }
                    }
                }
                onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(1)
                onNodeWithTag("rows").assertTextEquals("MEMUAT")
                val height = { tag: String -> onNodeWithTag(tag).getUnclippedBoundsInRoot().let { it.bottom - it.top }.value }
                // The five rows have 3, 2, 4, 2 and 3 lines, like the posts. One pixel per row is rounding.
                assertEquals(height("posts"), height("rows"), 5f, "at text scale $scale")
            }
        }
    }

    @Test
    fun softLimitBanner_showsItsCopy_andTheCtaFiresOnce() {
        var activated = 0
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    SoftLimitBanner(onActivatePremium = { activated++ }, premiumActivating = false)
                }
            }
            onNodeWithText(LIMIT_SOFT).assertExists()
            onNodeWithTag(SOFT_LIMIT_PREMIUM_TAG).assertTextEquals(ACTIVATE).performClick()
            waitForIdle()
            assertEquals(1, activated, "the banner CTA fires onActivatePremium exactly once")
        }
    }

    @Test
    fun softLimitBanner_whileActivating_rendersNothing() {
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    SoftLimitBanner(onActivatePremium = {}, premiumActivating = true)
                }
            }
            onNodeWithText(LIMIT_SOFT).assertDoesNotExist()
            onNodeWithText(ACTIVATING).assertDoesNotExist()
            onNodeWithTag(SOFT_LIMIT_PREMIUM_TAG).assertDoesNotExist()
        }
    }

    @Test
    fun hardLimitState_showsItsCopy_andTheCtaFiresOnce() {
        var activated = 0
        var retries = 0
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    HardLimitState(
                        onActivatePremium = { activated++ },
                        onRetry = { retries++ },
                        testTag = TAG,
                        premiumActivating = false,
                    )
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText(LIMIT_HARD).assertExists()
            onNodeWithTag(HARD_LIMIT_RETRY_TAG).assertDoesNotExist()
            onNodeWithTag(HARD_LIMIT_PREMIUM_TAG).assertTextEquals(ACTIVATE).performClick()
            waitForIdle()
            assertEquals(1, activated, "the hard-state CTA fires onActivatePremium exactly once")
            assertEquals(0, retries)
        }
    }

    @Test
    fun hardLimitState_whileActivating_showsTheActivatingBody_andARetry() {
        var activated = 0
        var retries = 0
        runComposeUiTest {
            setContent {
                NearYouTheme {
                    HardLimitState(
                        onActivatePremium = { activated++ },
                        onRetry = { retries++ },
                        testTag = TAG,
                        premiumActivating = true,
                    )
                }
            }
            onNodeWithTag(TAG).assertExists()
            onNodeWithText(ACTIVATING).assertExists()
            onNodeWithText(LIMIT_HARD).assertDoesNotExist()
            onNodeWithTag(HARD_LIMIT_PREMIUM_TAG).assertDoesNotExist()
            onNodeWithTag(HARD_LIMIT_RETRY_TAG).assertTextEquals(RETRY).performClick()
            waitForIdle()
            assertEquals(1, retries, "the activating retry fires onRetry exactly once")
            assertEquals(0, activated, "the activating state never reaches the paywall callback")
        }
    }
}
