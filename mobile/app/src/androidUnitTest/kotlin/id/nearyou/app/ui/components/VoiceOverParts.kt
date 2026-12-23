package id.nearyou.app.ui.components

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText

private const val VOICE_OVER_MAX_PARTS = 5

/**
 * What VoiceOver reads for the tappable element that holds [text]. Compose on iOS joins the first five text parts of
 * one tappable element and drops the rest (`NodeDescriptionCollector` in Compose 1.12.2 `Accessibility.ios.kt`). The
 * merged node and the unmerged tree both still list the dropped ones, so a test on either stays green when one is lost.
 * A tappable element inside this one is read on its own.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.voiceOverParts(text: String): List<String> =
    generateSequence(onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()) { it.parent }
        .first { it.config.isMergingSemanticsOfDescendants }
        .parts()
        .take(VOICE_OVER_MAX_PARTS)

private fun SemanticsNode.parts(): List<String> {
    val own =
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            ?: config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
    val nested =
        if (config.isClearingSemantics) emptyList() else children.filterNot { it.config.isMergingSemanticsOfDescendants }
    return listOfNotNull(own?.takeIf { it.isNotBlank() }) + nested.flatMap { it.parts() }
}
