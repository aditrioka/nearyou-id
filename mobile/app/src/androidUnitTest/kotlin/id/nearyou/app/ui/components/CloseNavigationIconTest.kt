package id.nearyou.app.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

private const val CLOSE_CD = "Tutup" // cta_close

/**
 * The shared full-screen-dialog ✕ (#623): one [CloseNavigationIcon] for the composer, Edit Profil and the paywall.
 * It announces "Tutup" (`cta_close`), keeps the 48dp touch target, carries the host's test tag through its
 * modifier, and fires its callback once per tap.
 *
 * `@Suppress("DEPRECATION")`: the v1 `runComposeUiTest` API the sibling component tests use (docs/11 § 2.7).
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class CloseNavigationIconTest {
    @Test
    fun announcesTutup_keepsTheHostTag_andClosesOncePerTap() =
        runComposeUiTest {
            var closed = 0
            setContent {
                NearYouTheme { CloseNavigationIcon(onClick = { closed++ }, modifier = Modifier.testTag("hostClose")) }
            }
            onNodeWithContentDescription(CLOSE_CD).assertExists()
            // M3 lays the IconButton out at 40dp; minimumInteractiveComponentSize gives it the 48dp TOUCH target.
            onNodeWithTag("hostClose")
                .assertHasClickAction()
                .assertTouchWidthIsEqualTo(48.dp)
                .assertTouchHeightIsEqualTo(48.dp)
                .performClick()
            assertEquals(1, closed)
        }
}
