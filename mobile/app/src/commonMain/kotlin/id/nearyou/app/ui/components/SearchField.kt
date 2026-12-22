package id.nearyou.app.ui.components

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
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
 * The single-line search field of the Cari screen and the Pesan list: a leading search glyph, a trailing clear button
 * while it holds text, and the keyboard's search action, which hides the keyboard before [onSubmit].
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    shape: Shape = TextFieldDefaults.shape,
    colors: TextFieldColors =
        TextFieldDefaults.colors(
            focusedIndicatorColor = MaterialTheme.colorScheme.primary,
            unfocusedIndicatorColor = MaterialTheme.colorScheme.outlineVariant,
        ),
) {
    val keyboard = LocalSoftwareKeyboardController.current
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.testTag(SEARCH_FIELD_TAG),
        singleLine = true,
        placeholder = { Text(text = placeholder) },
        leadingIcon = {
            Icon(
                painter = painterResource(Res.drawable.ic_action_search),
                contentDescription = stringResource(Res.string.search_icon_cd),
            )
        },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = onClear, modifier = Modifier.testTag(SEARCH_CLEAR_TAG)) {
                    Icon(
                        painter = painterResource(Res.drawable.ic_action_clear),
                        contentDescription = stringResource(Res.string.search_clear_cd),
                    )
                }
            }
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions =
            KeyboardActions(
                onSearch = {
                    keyboard?.hide()
                    onSubmit()
                },
            ),
        shape = shape,
        colors = colors,
    )
}
