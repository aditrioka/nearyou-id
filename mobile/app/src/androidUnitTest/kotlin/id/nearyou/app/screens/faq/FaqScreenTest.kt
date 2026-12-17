package id.nearyou.app.screens.faq

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import id.nearyou.app.screens.routing.FaqRoute
import id.nearyou.app.screens.routing.TestNavHost
import id.nearyou.app.theme.NearYouTheme
import id.nearyou.resources.theme.NearYouColorScheme
import org.junit.runner.RunWith
import org.koin.compose.KoinContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.mp.KoinPlatformTools
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

private val ENTRIES =
    listOf(
        "Apa yang terjadi kalau akun Google atau Apple hilang?" to
            "Akun NearYouID terikat ke akun Google atau Apple yang kamu pakai. Kalau akses ke akun itu hilang, kamu tidak " +
            "bisa masuk lagi ke akun NearYouID, dan aksesnya tidak bisa dipulihkan lewat email, nomor HP, atau kata sandi.",
        "Apakah akun Google dan akun Apple bisa digabung?" to
            "Akun Google dan akun Apple terpisah. Satu identifier = satu akun NearYouID",
        "Siapa yang bisa membaca chat?" to
            "Chat tidak dienkripsi end-to-end. Admin bisa membacanya untuk keperluan moderasi.",
        "Apa yang terjadi dengan username lama?" to
            "Setelah kamu ganti username, username lama akan ditahan selama 30 hari agar tidak langsung dipakai orang lain. " +
            "Ini untuk melindungi kamu dari impersonasi.",
        "Kapan kuota harian reset?" to
            "Kuota harian reset setiap hari sekitar jam 00:00-01:00 WIB. Waktu tepat bisa berbeda sedikit per akun.",
    )

/** Content of [FaqScreen] (`mobile-faq`). Opening it is covered in `SignInScreenTest` and `SettingsScreenTest`. */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@OptIn(ExperimentalTestApi::class)
class FaqScreenTest {
    @AfterTest
    fun tearDown() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
    }

    @Test
    fun lightTheme_showsTheFiveEntriesInOrder() = assertEntries(darkTheme = false)

    @Test
    fun darkTheme_showsTheFiveEntriesInOrder() = assertEntries(darkTheme = true)

    private fun assertEntries(darkTheme: Boolean) =
        runComposeUiTest {
            val scheme = if (darkTheme) NearYouColorScheme.dark else NearYouColorScheme.light
            setContent { NearYouTheme(darkTheme = darkTheme) { FaqScreen(onBack = {}) } }
            ENTRIES.forEach { (question, answer) ->
                onNode(hasText(question) and isHeading()).performScrollTo().assertIsDisplayed()
                onNodeWithText(answer).performScrollTo().assertIsDisplayed()
                assertEquals(scheme.onBackground, textColor(question))
                assertEquals(scheme.onSurfaceVariant, textColor(answer))
            }
            val headings = onAllNodes(isHeading()).fetchSemanticsNodes()
            assertEquals(
                ENTRIES.map { it.first },
                headings.mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString("") }.filter { it != "Pertanyaan umum" },
            )
        }

    private fun ComposeUiTest.textColor(text: String) =
        mutableListOf<TextLayoutResult>()
            .also { onNodeWithText(text).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }
            .first()
            .layoutInput.style.color

    // Nothing is bound: the page can neither call an API nor read a session.
    @Test
    fun theRoute_needsNoDependencies() {
        if (KoinPlatformTools.defaultContext().getOrNull() != null) stopKoin()
        startKoin { }
        runComposeUiTest {
            setContent { KoinContext { TestNavHost(FaqRoute) } }
            onNodeWithText("Pertanyaan umum").assertIsDisplayed()
            onNodeWithContentDescription("Kembali").assertIsDisplayed()
        }
    }
}
