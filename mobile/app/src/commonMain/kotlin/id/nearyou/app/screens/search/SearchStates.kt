package id.nearyou.app.screens.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import id.nearyou.app.ui.billing.rememberPremiumActivating
import id.nearyou.app.ui.components.ListCenteredMessageState
import id.nearyou.app.ui.components.ListStateButton
import id.nearyou.app.ui.components.PremiumGateAction
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_retry
import id.nearyou.resources.generated.resources.ic_workspace_premium_filled
import id.nearyou.resources.generated.resources.premium_activating_body
import id.nearyou.resources.generated.resources.search_premium_gate_body
import id.nearyou.resources.generated.resources.search_rate_limit_reset
import id.nearyou.resources.generated.resources.search_rate_limited
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.stringResource

/*
 * The Cari surface's non-result state composables (`mobile-search` § "Screen state mapping"), split out of
 * `SearchScreen.kt` to keep that file under the docs/11 ~400-line soft cap. Rendered only by `SearchScreen`.
 */

/** A state that only says something. */
@Composable
internal fun SearchMessage(
    message: String,
    icon: DrawableResource? = null,
) {
    ListCenteredMessageState(message = message, testTag = SEARCH_STATE_TAG, icon = icon)
}

/**
 * The Free-tier upsell panel — the reactive 403 gate, and the on-entry gate a known-Free viewer sees before
 * typing (#253). An informational body + an "Aktifkan Premium" CTA that invokes the hoisted
 * [onActivatePremium]; the host (`appEntryProvider`) pushes
 * `PaywallRoute(SEARCH_GATE)` (mobile-paywall-screen, #254). The panel itself holds no back-stack
 * reference — `SearchScreen` stays navigation-free. After a confirmed purchase the 403 is the server tier
 * lagging the webhook, so the panel shows the activating notice and a "Coba lagi" ([onRetry], the same
 * query again) in place of the paywall CTA (#517).
 */
@Composable
internal fun PremiumGateState(
    onActivatePremium: () -> Unit,
    onRetry: () -> Unit,
) {
    val activating = rememberPremiumActivating()
    ListCenteredMessageState(
        message = stringResource(if (activating) Res.string.premium_activating_body else Res.string.search_premium_gate_body),
        testTag = SEARCH_STATE_TAG,
        icon = Res.drawable.ic_workspace_premium_filled,
        rings = false,
    ) {
        // mobile-paywall-screen (#254): the CTA pushes PaywallRoute(SEARCH_GATE) via the host; while
        // activating (#517) it is "Coba lagi" re-running the query.
        PremiumGateAction(
            premiumActivating = activating,
            onActivatePremium = onActivatePremium,
            onRetry = onRetry,
            premiumTag = SEARCH_PREMIUM_CTA_TAG,
            retryTag = SEARCH_GATE_RETRY_TAG,
        )
    }
}

/**
 * The rate-limit surface (429): the `docs/03:245` copy with a live countdown derived from
 * [retryAfterSeconds] (floored to one minute via `capCountdownMinutes` — never a flash-clear), ticking
 * down per minute via monotonic [delay] (no wall-clock API). [minutesLeft] is where it starts when the surface comes
 * (back) on screen. When the countdown reaches zero the cap has
 * reset: the countdown is replaced by a "Coba lagi" retry control so the user MAY re-issue the query
 * ([onRetry]) — a deliberate user action, NOT an auto-fetch (which would silently re-consume the hourly
 * quota and, on a same-value re-limit, could stall on the conflated `RateLimited` state).
 */
@Composable
internal fun RateLimitedState(
    retryAfterSeconds: Long,
    minutesLeft: (retryAfterSeconds: Long) -> Int,
    onRetry: () -> Unit,
) {
    var remainingMinutes by remember(retryAfterSeconds) {
        mutableStateOf(minutesLeft(retryAfterSeconds))
    }
    LaunchedEffect(retryAfterSeconds) {
        while (remainingMinutes > 0) {
            delay(60_000)
            remainingMinutes -= 1
        }
    }
    if (remainingMinutes > 0) {
        SearchMessage(stringResource(Res.string.search_rate_limited, remainingMinutes))
        return
    }
    // The cap window has elapsed — the user may re-issue the query.
    ListCenteredMessageState(message = stringResource(Res.string.search_rate_limit_reset), testTag = SEARCH_STATE_TAG) {
        ListStateButton(text = stringResource(Res.string.cta_retry), onClick = onRetry)
    }
}
