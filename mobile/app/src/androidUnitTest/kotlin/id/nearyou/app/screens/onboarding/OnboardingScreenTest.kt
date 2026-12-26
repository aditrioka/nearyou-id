package id.nearyou.app.screens.onboarding

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import id.nearyou.app.screens.FakeSystemBack
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.resources.theme.NearYouColorScheme
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val USERNAME = "kopi_senja"
private const val USERNAME_TITLE = "Username kamu: @kopi_senja"
private const val USERNAME_BODY = "Kamu bisa mengubah username nanti dengan berlangganan Premium."
private const val DISCLOSURES_TITLE = "Yang perlu kamu tahu"
private const val ACCOUNT_LOSS =
    "Akun NearYouID terikat ke akun Google atau Apple yang kamu pakai. Kalau akses ke akun itu hilang, kamu tidak bisa " +
        "masuk lagi ke akun NearYouID, dan aksesnya tidak bisa dipulihkan lewat email, nomor HP, atau kata sandi."
private const val ACCOUNT_SEPARATION = "Akun Google dan akun Apple terpisah. Satu identifier = satu akun NearYouID"
private const val CHAT_MODERATION = "Chat tidak dienkripsi end-to-end. Admin bisa membacanya untuk keperluan moderasi."
private const val NEARBY = "Lihat yang terjadi di sekitarmu"
private const val NEARBY_BODY =
    "Baca postingan yang dibuat di sekitar lokasimu. NearYouID menampilkan post berdasarkan lokasi saat post dibuat, " +
        "bukan lokasi terkini penulis."
private const val LOCATION = "Lokasimu tetap samar"
private const val LOCATION_BODY =
    "Lokasi pastimu tidak pernah dibagikan ke pengguna lain. Yang terlihat di aplikasi hanya nama kota dan jarak " +
        "perkiraan, paling dekat 5 km."
private const val CHAT = "Ngobrol langsung 1:1"
private const val CHAT_BODY = "Lihat postingan menarik? Kirim pesan ke penulisnya. Postingannya ikut terlampir di chat."
private const val ART_DISTANCE = "min. 5 km"
private const val ART_CHAT = "Warungnya masih buka jam segini?"
private const val NEXT = "Lanjut"
private const val SKIP = "Lewati"
private const val START = "Mulai"

private val VERTICAL_SCROLL = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)

/** Render, paging, back and accessibility of [OnboardingScreen] (`mobile-onboarding`). Routing is in `RootRouterScreenTest`. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w412dp-h892dp")
@OptIn(ExperimentalTestApi::class)
class OnboardingScreenTest {
    private var finished = 0
    private val systemBack = FakeSystemBack()

    private fun ComposeUiTest.show(
        username: String = USERNAME,
        darkTheme: Boolean = false,
        fontScale: Float = 1f,
    ) = setContent {
        CompositionLocalProvider(
            LocalNavigationEventDispatcherOwner provides systemBack,
            LocalDensity provides Density(LocalDensity.current.density, fontScale),
        ) {
            NearYouTheme(darkTheme = darkTheme) { OnboardingScreen(username = username, onFinish = { finished++ }) }
        }
    }

    private fun ComposeUiTest.next() {
        onNodeWithText(NEXT).performClick()
        mainClock.advanceTimeBy(400) // past the double-tap pause, so the next tap counts
        waitForIdle()
    }

    private fun ComposeUiTest.back() {
        runOnUiThread { systemBack.back() }
        waitForIdle()
    }

    private fun ComposeUiTest.assertPage(title: String) {
        onNode(hasText(title) and isHeading()).assertIsDisplayed()
        onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)).assertExists()
    }

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.first()
    }

    private fun SemanticsNodeInteraction.textColor(): Color = textLayout().layoutInput.style.color

    @Test
    fun usernamePage_showsTheUsernameAndTheDisclosures_andOnlyLanjut() =
        runComposeUiTest {
            show()
            assertPage(USERNAME_TITLE)
            onNode(hasText(DISCLOSURES_TITLE) and isHeading()).assertIsDisplayed()
            listOf(USERNAME_BODY, ACCOUNT_LOSS, ACCOUNT_SEPARATION, CHAT_MODERATION).forEach {
                onNodeWithText(it).performScrollTo().assertIsDisplayed()
            }
            // No skip, no edit field, no way into the paywall: "Lanjut" is the only control.
            onAllNodes(hasClickAction()).assertCountEquals(1)
            onNode(hasClickAction()).assert(hasText(NEXT))
            onAllNodes(hasSetTextAction()).assertCountEquals(0)
            onNodeWithContentDescription("Slide", substring = true).assertDoesNotExist()
        }

    @Test
    fun withoutAUsername_theDisclosuresAreStillShown() =
        runComposeUiTest {
            show(username = "")
            assertPage(DISCLOSURES_TITLE)
            onNodeWithText("@", substring = true).assertDoesNotExist()
            onNodeWithText(USERNAME_BODY).assertDoesNotExist()
            listOf(ACCOUNT_LOSS, ACCOUNT_SEPARATION, CHAT_MODERATION).forEach { onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        }

    @Test
    fun slides_showTheirTextAndControls_andTheLastOneFinishes() =
        runComposeUiTest {
            show()
            next()
            listOf(NEARBY to NEARBY_BODY, LOCATION to LOCATION_BODY, CHAT to CHAT_BODY).forEachIndexed { index, (title, body) ->
                assertPage(title)
                onNodeWithText(body).assertIsDisplayed()
                onNodeWithContentDescription("Slide ${index + 1} dari 3").assertIsDisplayed()
                if (index < 2) {
                    onNodeWithText(SKIP).assertIsDisplayed()
                    onNodeWithText(START).assertDoesNotExist()
                    next()
                }
            }
            onNodeWithText(SKIP).assertDoesNotExist()
            onNodeWithText(NEXT).assertDoesNotExist()
            assertEquals(0, finished)
            onNodeWithText(START).performClick()
            assertEquals(1, finished)
        }

    @Test
    fun lewati_finishes() =
        runComposeUiTest {
            show()
            next()
            onNodeWithText(SKIP).performClick()
            assertEquals(1, finished)
        }

    @Test
    fun quickTapsOnLanjut_advanceOnePage() =
        runComposeUiTest {
            show()
            tapThreeTimesWhileThePageMoves()
            assertPage(NEARBY)
            next()
            // Into the last slide: a tap too many must not land on "Mulai".
            tapThreeTimesWhileThePageMoves()
            assertPage(CHAT)
            assertEquals(0, finished)
        }

    private fun ComposeUiTest.tapThreeTimesWhileThePageMoves() {
        mainClock.autoAdvance = false
        repeat(3) {
            onNodeWithText(NEXT).performClick()
            mainClock.advanceTimeBy(96)
        }
        mainClock.autoAdvance = true
        waitForIdle()
    }

    // Reduce Motion (iOS) and animator duration scale 0 (Android) both reach Compose as this scale.
    private object NoMotion : MotionDurationScale {
        override val scaleFactor = 0f
    }

    @Test
    fun withoutMotion_thePageChangesAtOnce() =
        runComposeUiTest(effectContext = NoMotion) {
            show()
            mainClock.autoAdvance = false
            onNodeWithText(NEXT).performClick()
            repeat(4) { mainClock.advanceTimeByFrame() }
            assertPage(NEARBY)
            onNodeWithText(USERNAME_TITLE).assertIsNotDisplayed()
        }

    // The page has already changed when the second tap lands, so only the pause after a tap can stop it.
    @Test
    fun withoutMotion_aDoubleTapAdvancesOnePage() =
        runComposeUiTest(effectContext = NoMotion) {
            show()
            mainClock.autoAdvance = false
            listOf(NEARBY to NEXT, LOCATION to NEXT, CHAT to START).forEach { (title, buttonAfter) ->
                onNodeWithText(NEXT).performClick()
                mainClock.advanceTimeBy(96)
                assertPage(title)
                onNodeWithText(buttonAfter).performClick()
                mainClock.advanceTimeBy(400)
                assertPage(title)
            }
            assertEquals(0, finished)
            onNodeWithText(START).performClick()
            assertEquals(1, finished)
        }

    @Test
    fun swiping_movesOnePageInEitherDirection() =
        runComposeUiTest {
            show()
            onRoot().performTouchInput { swipeLeft() }
            waitForIdle()
            assertPage(NEARBY)
            onRoot().performTouchInput { swipeLeft() }
            waitForIdle()
            assertPage(LOCATION)
            onRoot().performTouchInput { swipeRight() }
            waitForIdle()
            assertPage(NEARBY)
            onRoot().performTouchInput { swipeRight() }
            waitForIdle()
            assertPage(USERNAME_TITLE)
            assertEquals(0, finished)
        }

    @Test
    fun back_goesToThePreviousPage_andLeavesTheAppOnTheFirst() =
        runComposeUiTest {
            show()
            next()
            next()
            assertPage(LOCATION)
            back()
            assertPage(NEARBY)
            back()
            assertPage(USERNAME_TITLE)
            assertEquals(0, systemBack.leftTheApp)
            back()
            assertEquals(1, systemBack.leftTheApp)
            assertEquals(0, finished)
        }

    @Test
    fun theSlideSurvivesARestore() = restore(midPageChange = false)

    // Rotating the phone while a page is moving.
    @Test
    fun aRestoreDuringAPageChange_showsOneWholePage() = restore(midPageChange = true)

    private fun restore(midPageChange: Boolean) =
        runComposeUiTest {
            var saved: Map<String, List<Any?>>? = null
            var registry: SaveableStateRegistry? = null
            var generation by mutableStateOf(0)
            setContent {
                if (generation != -1) {
                    val current = remember(generation) { SaveableStateRegistry(restoredValues = saved, canBeSaved = { true }) }
                    registry = current
                    CompositionLocalProvider(
                        LocalSaveableStateRegistry provides current,
                        LocalNavigationEventDispatcherOwner provides systemBack,
                    ) {
                        NearYouTheme { OnboardingScreen(username = USERNAME, onFinish = { finished++ }) }
                    }
                }
            }
            next()
            next()
            assertPage(LOCATION)
            if (midPageChange) {
                mainClock.autoAdvance = false
                onNodeWithText(NEXT).performClick()
                mainClock.advanceTimeBy(96)
            }
            runOnUiThread {
                saved = registry!!.performSave()
                generation = -1
            }
            mainClock.autoAdvance = true
            waitForIdle()
            runOnUiThread { generation = 1 }
            waitForIdle()
            if (midPageChange) {
                val shown = listOf(LOCATION, CHAT).filter { onAllNodes(hasText(it) and isHeading()).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(1, shown.size, "between two pages: $shown")
                assertPage(shown.single())
            } else {
                assertPage(LOCATION)
            }
        }

    @Test
    fun thePicturesAreNotRead() =
        runComposeUiTest {
            show()
            next()
            next()
            assertPage(LOCATION)
            assertDrawnButNotRead(ART_DISTANCE)
            next()
            assertPage(CHAT)
            assertDrawnButNotRead(ART_CHAT)
        }

    /** The unmerged tree still holds the cleared nodes; the merged tree is what a screen reader gets. */
    private fun ComposeUiTest.assertDrawnButNotRead(text: String) {
        assertTrue(isDrawn(text), "$text is not drawn")
        onAllNodes(hasText(text)).assertCountEquals(0)
    }

    /** A picture that does not fit is measured but not placed, so it is still in the unmerged tree. */
    private fun ComposeUiTest.isDrawn(text: String) =
        onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    @Test
    fun lightTheme_usesTheThemesTextColours() = assertTextColours(darkTheme = false)

    @Test
    fun darkTheme_usesTheThemesTextColours() = assertTextColours(darkTheme = true)

    private fun assertTextColours(darkTheme: Boolean) =
        runComposeUiTest {
            val scheme = if (darkTheme) NearYouColorScheme.dark else NearYouColorScheme.light
            show(darkTheme = darkTheme)
            assertEquals(scheme.onBackground, onNodeWithText(ACCOUNT_LOSS).textColor())
            listOf(USERNAME_TITLE to USERNAME_BODY, NEARBY to NEARBY_BODY, LOCATION to LOCATION_BODY, CHAT to CHAT_BODY)
                .forEachIndexed { index, (title, body) ->
                    if (index > 0) next()
                    assertEquals(scheme.onBackground, onNodeWithText(title).textColor())
                    assertEquals(scheme.onSurfaceVariant, onNodeWithText(body).textColor())
                }
        }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun smallScreenWithLargeText_keepsTheButtonInViewAndScrolls() =
        runComposeUiTest {
            show(fontScale = 2f)
            val range = onNode(VERTICAL_SCROLL).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(range.maxValue() > 0f, "the page must be taller than its area, or this test proves nothing")
            val button = onNodeWithText(NEXT).fetchSemanticsNode()
            val buttonTop = button.positionInRoot.y
            assertTrue(buttonTop + button.size.height <= onRoot().fetchSemanticsNode().size.height, "the button is cut off")
            val last = onNodeWithText(CHAT_MODERATION).performScrollTo().fetchSemanticsNode()
            assertTrue(last.positionInRoot.y + last.size.height <= buttonTop, "the last disclosure cannot be read in full")
            // The slides scroll too.
            next()
            onNodeWithText(NEARBY_BODY).performScrollTo().assertIsDisplayed()
        }

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun landscape_showsEachSlidesTextInsteadOfThePicture() = assertSlidesNeedNoScrolling(fontScale = 1f, drawn = emptyList())

    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phone_showsTheTitlesAtTheSameHeight() = assertSlidesNeedNoScrolling(fontScale = 1f, drawn = listOf(ART_DISTANCE, ART_CHAT))

    @Test
    @Config(qualifiers = "w411dp-h914dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun phoneWithTheLargestText_showsTheTitlesAtTheSameHeight() =
        assertSlidesNeedNoScrolling(fontScale = 2f, drawn = listOf(ART_DISTANCE, ART_CHAT))

    // In full size the pictures would stand over the title.
    @Test
    @Config(qualifiers = "w402dp-h700dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeText_drawsThePicturesSmaller() =
        assertSlidesNeedNoScrolling(fontScale = 1.8f, drawn = listOf(ART_DISTANCE, ART_CHAT), smaller = true)

    @Test
    @Config(qualifiers = "w402dp-h600dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun largeTextOnALowScreen_leavesThePicturesOut() = assertSlidesNeedNoScrolling(fontScale = 1.8f, drawn = emptyList())

    private fun assertSlidesNeedNoScrolling(
        fontScale: Float,
        drawn: List<String>,
        smaller: Boolean = false,
    ) = runComposeUiTest {
        show(fontScale = fontScale)
        val seen = mutableSetOf<String>()
        val heights = mutableSetOf<Int>()
        val titleTops = mutableSetOf<Float>()
        listOf(NEARBY to NEARBY_BODY, LOCATION to LOCATION_BODY, CHAT to CHAT_BODY).forEach { (title, body) ->
            next()
            val area = onNode(VERTICAL_SCROLL).fetchSemanticsNode()
            assertEquals(0f, area.config[SemanticsProperties.VerticalScrollAxisRange].maxValue(), "$title needs no scrolling")
            onNodeWithText(title).assertIsDisplayed()
            onNodeWithText(body).assertIsDisplayed()
            val titleTop = onNodeWithText(title).fetchSemanticsNode().boundsInRoot.top
            listOf(ART_DISTANCE, ART_CHAT).filter { isDrawn(it) }.forEach { art ->
                seen += art
                val node = onAllNodesWithText(art, useUnmergedTree = true).fetchSemanticsNodes().first()
                assertTrue(node.boundsInRoot.bottom <= titleTop, "$art stands over the title")
                if (smaller) assertTrue(node.boundsInRoot.height < node.size.height - 1, "$art is not drawn smaller")
            }
            titleTops += titleTop
            heights += area.size.height
        }
        assertEquals(drawn, seen.toList())
        assertEquals(1, heights.size, "the page area changes its height: $heights")
        assertEquals(1, titleTops.size, "the titles jump: $titleTops")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLongestUsername_wrapsInFull() =
        runComposeUiTest {
            val longest = "a".repeat(60)
            show(username = longest, fontScale = 2f)
            val layout = onNodeWithText("Username kamu: @$longest").textLayout()
            assertTrue(layout.lineCount > 2, "60 characters at this size take several lines")
            assertFalse(layout.hasVisualOverflow, "the username is cut off")
        }
}
