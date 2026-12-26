package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import id.nearyou.app.theme.NearYouTheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `mobile-design-system` § "One user row for every list of people", with the widest content on a small phone. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class UserRowTest {
    @Test
    fun aLongNameKeepsTheBadgeAndTheControl_andEachHasItsOwnAction() =
        runComposeUiTest {
            var opened = 0
            var followed = 0
            val name = "N".repeat(50)
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    NearYouTheme {
                        Box(Modifier.width(320.dp)) {
                            UserRow(name, "u".repeat(60), isPremium = true, onClick = { opened++ }, modifier = Modifier.testTag("row")) {
                                FollowToggle(followed = false, enabled = true, onClick = { followed++ })
                            }
                        }
                    }
                }
            }
            val row = onNodeWithTag("row").assertHeightIsAtLeast(56.dp).getUnclippedBoundsInRoot()
            val badge =
                onNodeWithContentDescription("Akun Premium", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
            val control = onNodeWithText("Ikuti").assertIsDisplayed().getUnclippedBoundsInRoot()
            assertEquals(16f, (badge.right - badge.left).value, 0.5f)
            assertTrue(badge.right <= control.left && control.right <= row.right, "$badge, then $control, inside $row")
            val nameBounds = onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertTrue(nameBounds.bottom - nameBounds.top < 50.dp, "the name is one line: $nameBounds")

            onNodeWithText("Ikuti").performClick()
            assertEquals(0 to 1, opened to followed)
            onNodeWithTag("row").performClick()
            assertEquals(1 to 1, opened to followed)
        }

    @Test
    fun aRowWithoutAnAction_isNoTarget_andItsControlWorks() =
        runComposeUiTest {
            var tapped = 0
            setContent {
                NearYouTheme {
                    UserRow("Raka Pratama", "raka", isPremium = false, onClick = null, modifier = Modifier.testTag("row")) {
                        FollowToggle(followed = false, enabled = true, onClick = { tapped++ })
                    }
                }
            }
            onNodeWithTag("row").assertHasNoClickAction()
            onAllNodes(hasClickAction()).assertCountEquals(1)
            onNodeWithText("Ikuti").performClick()
            assertEquals(1, tapped)
        }

    // Nothing opens the profile from such a row, so the name must be readable on it.
    @Test
    @Config(qualifiers = "w360dp-h640dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aRowWithoutAnAction_showsTheWholeNameAtLargeText_withTheControlBelow() =
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    NearYouTheme {
                        UserRow("Raka Pratama", "raka.jkt", isPremium = true, onClick = null) {
                            FollowToggle(followed = true, enabled = true, onClick = {})
                        }
                    }
                }
            }
            for (text in listOf("Raka Pratama", "@raka.jkt")) {
                val layouts = mutableListOf<TextLayoutResult>()
                val node = onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                assertFalse(layouts.single().isLineEllipsized(0), "$text is cut")
            }
            // One stop for a screen reader, without the decorative initials.
            val person = onNodeWithText("Raka Pratama").fetchSemanticsNode()
            assertEquals(listOf("Raka Pratama", "@raka.jkt"), person.config[SemanticsProperties.Text].map { it.text })
            assertEquals(listOf("Akun Premium"), person.config[SemanticsProperties.ContentDescription])
            val control = onNode(hasClickAction()).getUnclippedBoundsInRoot()
            val nameBottom = onNodeWithText("Raka Pratama").getUnclippedBoundsInRoot().bottom
            assertTrue(control.top >= nameBottom && control.right <= 360.dp, "$control, the name ends at $nameBottom")
        }
}
