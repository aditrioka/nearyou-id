package id.nearyou.app.screens.routing

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.unveilIn
import androidx.compose.animation.veilOut
import androidx.compose.ui.graphics.Color
import androidx.navigation3.scene.Scene
import id.nearyou.app.ui.components.NearYouEasing

private const val OPEN_MILLIS = 250
private const val CLOSE_MILLIS = 220
private const val NEW_ROOT_MILLIS = 200

/** How dark the screen below gets while another one lies over it. */
private val Veil = Color.Black.copy(alpha = 0.25f)

/**
 * The transitions of the app's one `NavDisplay` (`mobile-app-scaffold` § "Screens open and close with a short directional
 * motion"): a pushed screen slides in from the right over the one below. A stack with another root (sign-in, sign-out, an
 * expired session) is no step to the side and fades.
 */
@OptIn(ExperimentalAnimationApi::class)
internal fun <T : Any> AnimatedContentTransitionScope<Scene<T>>.openScreen(): ContentTransform =
    if (initialState.root() == targetState.root()) {
        slideInHorizontally(tween(OPEN_MILLIS, easing = NearYouEasing)) { it } togetherWith veilOut(tween(OPEN_MILLIS), Veil)
    } else {
        fadeIn(tween(NEW_ROOT_MILLIS)) togetherWith fadeOut(tween(NEW_ROOT_MILLIS))
    }

/** The top screen slides out to the right. Predictive back uses it too, with the finger in place of the clock. */
@OptIn(ExperimentalAnimationApi::class)
internal fun closeScreen(): ContentTransform =
    unveilIn(tween(CLOSE_MILLIS), Veil) togetherWith slideOutHorizontally(tween(CLOSE_MILLIS, easing = NearYouEasing)) { it }

private fun Scene<*>.root(): Any = (previousEntries + entries).first().contentKey
