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
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The small text button beside other content (`mobile-design-system` § "Small actions share one pill button"): 36 dp
 * high, up to 44 dp with larger text, inside Material's 48 dp touch target. [filled] in `primary`, else outlined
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
    // Grows with the text, but stays inside a 48 dp top bar: at the largest text of an iPhone, 1.8 times, 36.sp is 65 dp.
    // Never lower than the label's line of 20.sp, which passes 44 dp only above 2.2 times, more than a phone offers.
    // Not heightIn: the button's 48 dp touch target would fill it.
    val height = with(LocalDensity.current) { maxOf(36.sp.toDp().coerceIn(36.dp, 44.dp), 20.sp.toDp()) }
    val sized = modifier.height(height)
    val padding = PaddingValues(horizontal = 16.dp)
    val label: @Composable RowScope.() -> Unit = { Text(text = text, fontWeight = FontWeight.Bold, maxLines = 1) }
    if (filled) {
        Button(onClick = onClick, modifier = sized, enabled = enabled, contentPadding = padding, content = label)
    } else {
        val colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
        OutlinedButton(onClick = onClick, modifier = sized, enabled = enabled, colors = colors, contentPadding = padding, content = label)
    }
}
