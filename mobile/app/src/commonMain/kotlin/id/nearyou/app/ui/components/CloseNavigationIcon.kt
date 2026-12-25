package id.nearyou.app.ui.components

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_close
import id.nearyou.resources.generated.resources.ic_action_clear
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * The close affordance of a full-screen dialog surface (the M3 `TopAppBar` `navigationIcon` slot): the
 * `ic_action_clear` ✕ glyph, described "Tutup" (`cta_close`), in an M3 [IconButton]. One shared composable for
 * the post composer, Edit Profil, and the paywall (docs/11 § 4 rule of three, #623), and the close button that
 * [NearYouSnackbarHost] draws when a snackbar asks for one. It takes the ambient
 * content color, like its sibling [BackNavigationIcon]. The host passes its own test tag through [modifier].
 */
@Composable
fun CloseNavigationIcon(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            painter = painterResource(Res.drawable.ic_action_clear),
            contentDescription = stringResource(Res.string.cta_close),
        )
    }
}
