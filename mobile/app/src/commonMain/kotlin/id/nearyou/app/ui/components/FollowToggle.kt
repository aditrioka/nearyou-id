package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.profile_follow
import id.nearyou.resources.generated.resources.profile_unfollow
import org.jetbrains.compose.resources.stringResource

/**
 * The inline follow toggle — mockup frame 7's identity-row "Ikuti" (`btn tonal sm`: tonal, 34 dp tall and
 * taller only with larger text, 16 dp side padding, pill, bold label), shared by the follow-list rows and the
 * post-detail header. Not followed → `FilledTonalButton` "Ikuti"; followed → an `OutlinedButton` "Mengikuti" at the same metrics (the
 * profile toggle's followed treatment). The M3 button keeps its 48 dp minimum touch target around the 34 dp
 * visual. Copy is the shipped profile toggle's. Stateless: the host owns the optimistic value and the write.
 */
@Composable
fun FollowToggle(
    followed: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Grows with the text so the label is never cut. Not heightIn: the button's 48 dp touch target would fill it.
    val buttonModifier = modifier.height(with(LocalDensity.current) { 34.sp.toDp() }.coerceAtLeast(34.dp))
    val padding = PaddingValues(horizontal = 16.dp)
    if (followed) {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = buttonModifier, contentPadding = padding) {
            Text(text = stringResource(Res.string.profile_unfollow), fontWeight = FontWeight.Bold)
        }
    } else {
        FilledTonalButton(onClick = onClick, enabled = enabled, modifier = buttonModifier, contentPadding = padding) {
            Text(text = stringResource(Res.string.profile_follow), fontWeight = FontWeight.Bold)
        }
    }
}
