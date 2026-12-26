package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.FontScale
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val HINT = "Cari percakapan"

/** [PillTextField] through [SearchField]; the chat input's part (several lines, the send button) is in `ChatThreadScreenTest`. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class PillTextFieldTest {
    private var text by mutableStateOf("")
    private var submits = 0

    private fun ComposeUiTest.showField(fontScale: Float) =
        setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.FontScale(fontScale)) {
                NearYouTheme {
                    Box(Modifier.width(336.dp)) {
                        SearchField(
                            value = text,
                            onValueChange = { text = it },
                            onSubmit = { submits++ },
                            onClear = { text = "" },
                            placeholder = HINT,
                        )
                    }
                }
            }
        }

    @Test
    fun theFieldAndItsButton_areFullTouchTargets_atEveryTextSize() {
        for (fontScale in listOf(1f, 2f)) {
            text = "rina"
            runComposeUiTest {
                showField(fontScale)
                val field = onNodeWithTag(SEARCH_FIELD_TAG).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
                onNodeWithTag(SEARCH_CLEAR_TAG).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
                val clear = onNodeWithTag(SEARCH_CLEAR_TAG).getUnclippedBoundsInRoot()
                assertTrue(clear.left >= field.left && clear.right <= field.right, "$clear in $field")
                assertTrue(clear.top >= field.top && clear.bottom <= field.bottom, "$clear in $field")
                if (fontScale == 1f) onNodeWithTag(SEARCH_FIELD_TAG).assertHeightIsEqualTo(48.dp)
            }
        }
    }

    @Test
    fun theHint_givesWayToTheText_andTheButtonsWork() =
        runComposeUiTest {
            showField(fontScale = 1f)
            onNodeWithText(HINT, useUnmergedTree = true).assertExists()
            onNodeWithTag(SEARCH_CLEAR_TAG).assertDoesNotExist()

            onNodeWithTag(SEARCH_FIELD_TAG).performTextInput("rina")
            assertEquals("rina", text)
            onNodeWithText(HINT, useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag(SEARCH_FIELD_TAG).performImeAction()
            assertEquals(1, submits)

            onNodeWithTag(SEARCH_CLEAR_TAG).performClick()
            assertEquals("", text)
        }
}
