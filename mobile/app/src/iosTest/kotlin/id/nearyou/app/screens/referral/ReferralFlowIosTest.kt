package id.nearyou.app.screens.referral

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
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

/** iOS counterpart of the Robolectric `ReferralScreenTest`: the share action on Kotlin/Native. */
@Suppress("DEPRECATION")
@OptIn(ExperimentalTestApi::class)
class ReferralFlowIosTest {
    private val sharer = FakeTextSharer()

    @AfterTest
    fun tearDown() = stopFlowTestKoin()

    @Test
    fun tappingBagikanSharesTheInvitationOnce() {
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
}
