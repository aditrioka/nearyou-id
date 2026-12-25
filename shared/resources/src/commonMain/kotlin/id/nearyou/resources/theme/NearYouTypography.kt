package id.nearyou.resources.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.plus_jakarta_sans
import org.jetbrains.compose.resources.Font

/**
 * Brand `FontFamily` for `NearYouTheme` — Plus Jakarta Sans variable font
 * (OFL-licensed, Tokotype, designed for Pemprov DKI Jakarta) bundled via
 * Compose Multiplatform Resources at `composeResources/font/plus_jakarta_sans.ttf`.
 *
 * Exposed as a separate `@Composable` so the consumer (`NearYouTheme`) can pass it
 * to `FontFamilyResolver.preload(...)` inside a `LaunchedEffect` for canonical
 * defensive font loading per [JetBrains CMP Resources usage docs](https://kotlinlang.org/docs/multiplatform/compose-multiplatform-resources-usage.html)
 * + the documented JetBrains pattern for handling font-load failures
 * (issues [#4111](https://github.com/JetBrains/compose-multiplatform/issues/4111),
 * [#3472](https://github.com/JetBrains/compose-multiplatform/issues/3472),
 * [#4387](https://github.com/JetBrains/compose-multiplatform/issues/4387)).
 * `preload()` is suspend → exception-catching is legal in its coroutine scope,
 * unlike inside an `@Composable` (where Compose's compiler invariant forbids
 * `runCatching` / `try` / `catch` around composable calls).
 */
@Composable
fun brandFontFamily(): FontFamily = FontFamily(Font(Res.font.plus_jakarta_sans))

/**
 * Brand typography for `NearYouTheme` — applies the supplied `brandFamily` to all
 * 13 Material 3 type roles (`displayLarge` through `labelSmall`). Per `design.md`
 * Decision 5 (amended post-apply-phase-discovery to use the canonical CMP
 * preload pattern).
 *
 * Pure transformation: takes a `FontFamily`, returns a `Typography`. The caller
 * (`NearYouTheme`) is responsible for ensuring the family is preload-validated
 * before passing it in — if the font load fails, the caller falls back to
 * vanilla `Typography()` and never invokes this function with the failed family.
 */
@Composable
fun nearYouTypography(brandFamily: FontFamily): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = brandFamily),
        displayMedium = base.displayMedium.copy(fontFamily = brandFamily),
        displaySmall = base.displaySmall.copy(fontFamily = brandFamily),
        headlineLarge = base.headlineLarge.copy(fontFamily = brandFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = brandFamily),
        headlineSmall = base.headlineSmall.copy(fontFamily = brandFamily),
        titleLarge = base.titleLarge.copy(fontFamily = brandFamily),
        titleMedium = base.titleMedium.copy(fontFamily = brandFamily),
        titleSmall = base.titleSmall.copy(fontFamily = brandFamily),
        bodyLarge = base.bodyLarge.copy(fontFamily = brandFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = brandFamily),
        bodySmall = base.bodySmall.copy(fontFamily = brandFamily),
        labelLarge = base.labelLarge.copy(fontFamily = brandFamily),
        labelMedium = base.labelMedium.copy(fontFamily = brandFamily),
        labelSmall = base.labelSmall.copy(fontFamily = brandFamily),
    )
}

/** The title of the 48 dp top bar (compact-shell-bars); no Material role has this size. */
val Typography.topBarTitle: TextStyle
    get() = titleMedium.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)

/** The feed tabs' label (compact-shell-bars). The open tab draws it bold. */
val Typography.feedTab: TextStyle
    get() = titleSmall.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)

/** The text of a row in a list: a post's text, a name, a state's explanation (flat-post-rows). */
val Typography.rowText: TextStyle
    get() = bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp, letterSpacing = 0.sp)

/** What stands beside or below a name in a row: the handle and the age. */
val Typography.rowMeta: TextStyle
    get() = bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp)

/** The smallest text of a row: the location line and the counts. */
val Typography.rowSmall: TextStyle
    get() = bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp)

/** The title of a screen without rows (`ListMessageContent`) and of the login sheet. */
val Typography.stateTitle: TextStyle
    get() = headlineSmall.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold)

/** A post's text on its own page, larger than the replies below it (flat-post-screens). */
val Typography.postText: TextStyle
    get() = bodyLarge.copy(fontSize = 17.sp, lineHeight = 24.sp, letterSpacing = 0.sp)

/** The text while writing or editing a post (flat-post-screens). */
val Typography.writingText: TextStyle
    get() = bodyLarge.copy(fontSize = 18.sp, lineHeight = 26.sp, letterSpacing = 0.sp)

/** The headline of the sign-in page (compact-settings-signin). */
val Typography.signInHeadline: TextStyle
    get() = headlineLarge.copy(fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.6).sp)
