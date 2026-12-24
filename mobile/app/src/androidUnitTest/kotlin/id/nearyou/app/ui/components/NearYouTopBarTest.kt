package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertLeftPositionInRootIsEqualTo
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val BAR = "bar"
private const val TITLE = "Postingan"

/** `mobile-design-system` § "One 48 dp top bar for every screen". */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi")
@OptIn(ExperimentalTestApi::class)
class NearYouTopBarTest {
    @Test
    fun itIs48dpHigh_andTheTitleStartsInOnePlace_atEveryFontSize() {
        for (fontScale in listOf(1f, 2f)) {
            for (withButton in listOf(false, true)) {
                runComposeUiTest {
                    setContent {
                        DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                            NearYouTheme {
                                NearYouTopBar(
                                    modifier = Modifier.testTag(BAR),
                                    navigationIcon = { if (withButton) BackNavigationIcon(onBack = {}) },
                                    title = { TopBarTitle(TITLE) },
                                )
                            }
                        }
                    }
                    onNodeWithTag(BAR).assertHeightIsEqualTo(48.dp)
                    onNodeWithText(TITLE)
                        .assertLeftPositionInRootIsEqualTo(if (withButton) 56.dp else 16.dp)
                        .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                    if (withButton) onNode(hasClickAction()).assertTouchHeightIsEqualTo(48.dp).assertTouchWidthIsEqualTo(48.dp)
                }
            }
        }
    }

    @Test
    fun theStatusBarIsAddedOnce() {
        val statusBar = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0)).build()

        fun barHeightIs(
            expected: Int,
            around: @Composable (content: @Composable () -> Unit) -> Unit,
        ) = runComposeUiTest {
            setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(statusBar)) {
                    NearYouTheme { around { NearYouTopBar(Modifier.testTag(BAR), title = { TopBarTitle(TITLE) }) } }
                }
            }
            onNodeWithTag(BAR).assertHeightIsEqualTo(expected.dp)
        }
        barHeightIs(72) { it() }
        barHeightIs(48) { Box(Modifier.consumeWindowInsets(WindowInsets.systemBars)) { it() } }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aLongTitle_isCutBeforeTheAction() =
        runComposeUiTest {
            val long = "Judul yang jauh lebih panjang daripada lebar layar ponsel mana pun"
            setContent {
                NearYouTheme {
                    Box(Modifier.width(360.dp)) {
                        NearYouTopBar(
                            modifier = Modifier.fillMaxWidth(),
                            actions = { TextButton(onClick = {}) { Text("Simpan") } },
                            title = { TopBarTitle(long) },
                        )
                    }
                }
            }
            val layouts = mutableListOf<TextLayoutResult>()
            val title = onNodeWithText(long)
            title.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertEquals(1, layouts.single().lineCount)
            assertTrue(layouts.single().isLineEllipsized(0))
            val action = onNode(hasClickAction()).getUnclippedBoundsInRoot()
            assertTrue(title.getUnclippedBoundsInRoot().right <= action.left && action.right <= 360.dp)
        }
}
