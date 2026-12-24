package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The small text button beside other content (`mobile-design-system` § "Small actions share one pill button"): 36 dp
 * high, higher with larger text, inside Material's 48 dp touch target. [filled] in `primary`, else outlined
 * with `onSurface` text.
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = false,
) {
    // Grows with the text so the label is never cut. Not heightIn: the button's 48 dp touch target would fill it.
    val sized = modifier.height(with(LocalDensity.current) { 36.sp.toDp() }.coerceAtLeast(36.dp))
    val padding = PaddingValues(horizontal = 16.dp)
    val label: @Composable RowScope.() -> Unit = { Text(text = text, fontWeight = FontWeight.Bold, maxLines = 1) }
    if (filled) {
        Button(onClick = onClick, modifier = sized, enabled = enabled, contentPadding = padding, content = label)
    } else {
        val colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
        OutlinedButton(onClick = onClick, modifier = sized, enabled = enabled, colors = colors, contentPadding = padding, content = label)
    }
}
