package id.nearyou.app.screens.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import id.nearyou.app.screens.onboarding.announcePage
import id.nearyou.app.ui.components.rememberScreenReaderOn
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.post_create_char_counter
import id.nearyou.resources.generated.resources.post_create_discard_confirm
import id.nearyou.resources.generated.resources.post_create_discard_keep
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.topBarTitle
import id.nearyou.resources.theme.writingText
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

/*
 * What the composer, the editor and the reply field share (flat-post-screens, mockup frames 6 and 7).
 * [leaveAskingFirst] serves any screen that holds unsaved changes.
 */

/**
 * Leaves a writing screen, and while [asksFirst] asks before the text is lost, as long as it [isTopEntry] of the back
 * stack. Returns what the ✕ calls; system back and the back gesture do the same. On the dialog, back and a tap outside
 * keep the text.
 */
@Composable
internal fun leaveAskingFirst(
    asksFirst: Boolean,
    isTopEntry: Boolean,
    title: String,
    body: String,
    dialogTag: String,
    onLeave: () -> Unit,
): () -> Unit {
    // Not saveable: after a rotation the text is still there and the question can be asked again.
    var asking by remember { mutableStateOf(false) }
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = isTopEntry && asksFirst,
        onBackCompleted = { asking = true },
    )
    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            modifier = Modifier.testTag(dialogTag),
            title = { Text(text = title, style = MaterialTheme.typography.topBarTitle) },
            text = { Text(text = body) },
            confirmButton = {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            asking = false
                            onLeave()
                        },
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(Res.string.post_create_discard_confirm), fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = { asking = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text(text = stringResource(Res.string.post_create_discard_keep), fontWeight = FontWeight.Bold)
                    }
                }
            },
        )
    }
    // Not the top one: this screen is already sliding away, so there is nothing to ask.
    return { if (asksFirst && isTopEntry) asking = true else onLeave() }
}

/** TalkBack says the name up to 0.6 s after the screen opened. */
private const val SCREEN_NAME_MILLIS: Long = 1_000

/**
 * For the text field of a writing screen: puts the cursor into it when the screen opens, once. Coming back from the
 * paywall or a rotation does not open the keyboard again. With a screen reader on, the cursor waits until the name of the
 * screen is said: TalkBack otherwise starts at the last text of the page (the counter) or skips the name.
 */
@Composable
internal fun rememberWritingFocus(title: String): FocusRequester {
    val focusRequester = remember { FocusRequester() }
    var focused by rememberSaveable { mutableStateOf(false) }
    val screenReaderOn = rememberScreenReaderOn()
    LaunchedEffect(Unit) {
        // A screen reader follows the cursor past the bar, so the screen says its name: Android by paneTitle, iOS by this call.
        announcePage(title)
        if (focused) return@LaunchedEffect
        if (screenReaderOn) delay(SCREEN_NAME_MILLIS)
        // Wait one frame: a first-composition requestFocus can race the focus system's attachment pass.
        withFrameNanos {}
        focused = true
        focusRequester.requestFocus()
    }
    return focusRequester
}

/** Blue while it works, Material's grey while it does not (the default would be a pale blue). */
@Composable
internal fun writingIconColors(): IconButtonColors =
    IconButtonDefaults.iconButtonColors(
        contentColor = MaterialTheme.colorScheme.primary,
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
    )

/**
 * A text field without a box. A Material field is at least 56 dp high and has a fixed inner padding. The cursor starts
 * behind the text it opens with; Compose's own field for a String starts in front of it.
 */
@Composable
internal fun PlainTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    minLines: Int = 1,
    // Part of the field, so a tap on it sets the cursor.
    contentPadding: PaddingValues = PaddingValues(),
) {
    val textStyle = MaterialTheme.typography.writingText
    var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    var lastText by remember(value) { mutableStateOf(value) }
    BasicTextField(
        value = field.copy(text = value),
        onValueChange = { changed ->
            field = changed
            // A moved cursor is not a changed text.
            if (changed.text != lastText) {
                lastText = changed.text
                onValueChange(changed.text)
            }
        },
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle.copy(color = MaterialTheme.colorScheme.onSurface),
        minLines = minLines,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { innerField ->
            Box(modifier = Modifier.padding(contentPadding)) {
                if (value.isEmpty()) Text(text = placeholder, style = textStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                innerField()
            }
        },
    )
}

/** The bar directly above the keyboard, or above the navigation bar without one, under a 1 dp line. */
@Composable
internal fun KeyboardBar(content: @Composable ColumnScope.() -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding().imePadding()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.surfaceContainerHighest)
        content()
    }
}

/** "26/280" and a ring that fills up to the limit; both in the error color over it. The ring says nothing the number does not. */
@Composable
internal fun CharCounter(
    count: Int,
    overLimit: Boolean,
    modifier: Modifier = Modifier,
) {
    val error = MaterialTheme.colorScheme.error
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(Res.string.post_create_char_counter, count),
            style = MaterialTheme.typography.rowSmall,
            color = if (overLimit) error else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CircularProgressIndicator(
            progress = { count / MAX_POST_CONTENT_CODE_POINTS.toFloat() },
            modifier = Modifier.size(26.dp).clearAndSetSemantics {},
            color = if (overLimit) error else MaterialTheme.colorScheme.primary,
            strokeWidth = 2.6.dp,
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            strokeCap = StrokeCap.Butt,
            gapSize = 0.dp,
        )
    }
}

/** Why something failed, below the text, with an [action] where there is one. It scrolls into view when it appears. */
@Composable
internal fun WritingError(
    message: String,
    modifier: Modifier = Modifier,
    action: @Composable () -> Unit = {},
) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(message) {
        // The first layout with the error comes after this effect.
        withFrameNanos {}
        requester.bringIntoView()
    }
    Column(
        modifier = modifier.fillMaxWidth().bringIntoViewRequester(requester).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = message, style = MaterialTheme.typography.rowMeta, color = MaterialTheme.colorScheme.error)
        action()
    }
}
