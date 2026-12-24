package id.nearyou.app.ui.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.ic_action_clear
import id.nearyou.resources.generated.resources.ic_action_search
import id.nearyou.resources.generated.resources.search_clear_cd
import id.nearyou.resources.generated.resources.search_icon_cd
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/** Test tag on the search text field. */
const val SEARCH_FIELD_TAG: String = "searchField"

/** Test tag on the clear affordance (visible while the field is non-empty). */
const val SEARCH_CLEAR_TAG: String = "searchClear"

/**
 * The single-line search field of the Cari screen and the Pesan list: a 40 dp pill ([PillTextField]) with a leading search
 * glyph, a trailing clear button while it holds text, and the keyboard's search action, which hides the keyboard before
 * [onSubmit].
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    PillTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = placeholder,
        modifier = modifier.testTag(SEARCH_FIELD_TAG),
        inset = 4.dp,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions =
            KeyboardActions(
                onSearch = {
                    keyboard?.hide()
                    onSubmit()
                },
            ),
        leading = {
            Icon(
                painter = painterResource(Res.drawable.ic_action_search),
                contentDescription = stringResource(Res.string.search_icon_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 12.dp, end = 8.dp).size(20.dp),
            )
        },
        trailing = {
            if (value.isEmpty()) {
                Spacer(Modifier.width(12.dp))
            } else {
                IconButton(onClick = onClear, modifier = Modifier.size(48.dp).testTag(SEARCH_CLEAR_TAG)) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_action_clear),
                        contentDescription = stringResource(Res.string.search_clear_cd),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
    )
}
