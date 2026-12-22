package id.nearyou.app.screens.referral

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import id.nearyou.app.referral.ReferralRepository
import id.nearyou.app.referral.ReferralState
import id.nearyou.app.screens.startFlowTestKoin
import id.nearyou.app.screens.stopFlowTestKoin
import id.nearyou.app.share.FakeTextSharer
import id.nearyou.app.share.TextSharer
import id.nearyou.app.theme.NearYouTheme
import org.koin.compose.KoinContext
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** iOS counterpart of the Robolectric `ReferralScreenTest`: the share action on Kotlin/Native. */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class ReferralFlowIosTest {
    private val sharer = FakeTextSharer()

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    private fun startKoinWithLoadedCode() =
        startFlowTestKoin(
            module {
                single<ReferralRepository> {
                    object : ReferralRepository {
                        override suspend fun loadState() =
                            ReferralState(inviteCode = "a3f7k2mq", grantedReferrals = 3, milestone = 5, inviterRewardClaimed = false)
                    }
                }
                single<TextSharer> { sharer }
            },
        )

    @Test
    fun tappingBagikanSharesTheInvitationOnce() {
        startKoinWithLoadedCode()
        runComposeUiTest {
            setContent { KoinContext { NearYouTheme { ReferralScreen(onBack = {}) } } }
            waitForIdle()
            onNodeWithText("Bagikan").performClick()
            waitForIdle()
            assertEquals(
                listOf("Yuk, gabung di NearYouID! Masukkan kode undanganku saat mendaftar: a3f7k2mq"),
                sharer.shared,
            )
        }
    }

    // Here and not in the Robolectric test, because Robolectric has no real text widths.
    @Test
    fun largeTextOnANarrowScreenStacksTheButtonsInsteadOfBreakingAWord() {
        startKoinWithLoadedCode()
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.8f)) {
                    Box(Modifier.requiredWidth(320.dp)) {
                        KoinContext { NearYouTheme { ReferralScreen(onBack = {}) } }
                    }
                }
            }
            waitForIdle()
            val layouts = mutableListOf<TextLayoutResult>()
            onNodeWithText("Bagikan", useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertEquals(1, layouts.single().lineCount, "Bagikan broke across lines")
            val copy = onNodeWithText("Salin kode").getUnclippedBoundsInRoot()
            val share = onNodeWithText("Bagikan").getUnclippedBoundsInRoot()
            assertTrue(share.top - copy.bottom >= 7.dp, "no gap between the stacked buttons: $copy $share")
        }
    }
}
