package id.nearyou.app.screens.post

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.post_create_char_counter
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.writingText
import org.jetbrains.compose.resources.stringResource

/*
 * What the composer, the editor and the reply field share (flat-post-screens, mockup frames 6 and 7).
 */

/** Blue while it works, Material's grey while it does not (the default would be a pale blue). */
@Composable
internal fun writingIconColors(): IconButtonColors =
    IconButtonDefaults.iconButtonColors(
        contentColor = MaterialTheme.colorScheme.primary,
        disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
    )

/** A text field without a box. A Material field is at least 56 dp high and has a fixed inner padding. */
@Composable
internal fun PlainTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.writingText,
    enabled: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    // Part of the field, so a tap on it sets the cursor.
    contentPadding: PaddingValues = PaddingValues(),
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        textStyle = textStyle.copy(color = MaterialTheme.colorScheme.onSurface),
        minLines = minLines,
        maxLines = maxLines,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { field ->
            Box(modifier = Modifier.padding(contentPadding)) {
                if (value.isEmpty()) Text(text = placeholder, style = textStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                field()
            }
        },
    )
}

/** The filled button at the right end of the 48 dp top bar: "Posting", "Simpan". */
@Composable
internal fun TopBarButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = 16.dp),
        // Grows with the text, but not over the bar. Not heightIn: the button's 48 dp touch target would fill it.
        modifier = modifier.padding(end = 8.dp).height(with(LocalDensity.current) { 36.sp.toDp() }.coerceIn(36.dp, 48.dp)),
    ) {
        Text(text = text, style = MaterialTheme.typography.rowMeta, fontWeight = FontWeight.Bold, maxLines = 1)
    }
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
