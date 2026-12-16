package id.nearyou.app.screens.onboarding

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `mobile-onboarding` and `mobile-faq`: every text comes from the string catalog, every colour from the theme, and the
 * onboarding texts make no claim about how far a location is blurred (only the smallest distance the app shows).
 */
class OnboardingSourceGuardTest {
    private val sources =
        listOf("screens/onboarding", "screens/faq")
            .flatMap { File("src/commonMain/kotlin/id/nearyou/app/$it").listFiles().orEmpty().toList() }
            .associate { file ->
                val withoutBlocks = Regex("""/\*[\s\S]*?\*/""").replace(file.readText(), " ")
                file.name to withoutBlocks.lineSequence().joinToString("\n") { it.substringBefore("//") }
            }

    @Test
    fun noStringAndNoColourLiterals() {
        assertTrue(sources.keys.containsAll(listOf("OnboardingScreen.kt", "OnboardingArt.kt", "FaqScreen.kt")))
        assertEquals(emptySet(), sources.filterValues { "\"" in it }.keys, "texts belong in strings.xml")
        assertEquals(
            emptySet(),
            sources.filterValues { Regex("""Color\(|Color\.[A-Z]""").containsMatchIn(it) }.keys,
            "colours come from the theme",
        )
    }

    @Test
    fun theOnlyDistanceIsTheSmallestOneShown() {
        val texts =
            Regex("""<string name="onboarding_[^"]*"[^>]*>([^<]*)</string>""")
                .findAll(File("../../shared/resources/src/commonMain/composeResources/values/strings.xml").readText())
                .map { it.groupValues[1] }
                .toList()
        assertTrue(texts.size > 10, "the onboarding strings were not found")
        val distances = texts.flatMap { text -> Regex("""\d+\s*(km|m)\b""").findAll(text).map { it.value } }
        assertEquals(setOf("5 km"), distances.toSet())
        assertEquals(emptyList(), texts.filter { Regex("±|disamarkan|radius", RegexOption.IGNORE_CASE).containsMatchIn(it) })
    }
}
