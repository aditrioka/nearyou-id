package id.nearyou.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.profile_follow
import id.nearyou.resources.generated.resources.profile_unfollow
import org.jetbrains.compose.resources.stringResource

/**
 * The follow toggle of the profile header, the follow-list rows and the post-detail header: a filled [PillButton]
 * "Ikuti", or an outlined "Mengikuti" once [followed]. Stateless: the host owns the optimistic value and the write.
 */
@Composable
fun FollowToggle(
    followed: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PillButton(
        text = stringResource(if (followed) Res.string.profile_unfollow else Res.string.profile_follow),
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        filled = !followed,
    )
}
