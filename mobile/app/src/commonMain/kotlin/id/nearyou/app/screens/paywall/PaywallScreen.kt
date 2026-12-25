package id.nearyou.app.screens.paywall

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import id.nearyou.app.billing.PremiumEntitlementSession
import id.nearyou.app.config.PRIVACY_POLICY_URL
import id.nearyou.app.config.TERMS_URL
import id.nearyou.app.config.devicePlatform
import id.nearyou.app.infra.revenuecat.PaywallPeriod
import id.nearyou.app.infra.revenuecat.PurchaseController
import id.nearyou.app.infra.revenuecat.RestoreResult
import id.nearyou.app.screens.routing.PaywallEntry
import id.nearyou.app.ui.components.CloseNavigationIcon
import id.nearyou.app.ui.components.ListErrorState
import id.nearyou.app.ui.components.ListMessageContent
import id.nearyou.app.ui.components.ListScrollableState
import id.nearyou.app.ui.components.ListStateButton
import id.nearyou.app.ui.components.NearYouTopBar
import id.nearyou.app.ui.components.ScrollWithFooter
import id.nearyou.app.ui.components.openOrIgnore
import id.nearyou.resources.generated.resources.Res
import id.nearyou.resources.generated.resources.cta_activate_premium
import id.nearyou.resources.generated.resources.cta_close
import id.nearyou.resources.generated.resources.cta_continue
import id.nearyou.resources.generated.resources.ic_premium_star
import id.nearyou.resources.generated.resources.ic_workspace_premium
import id.nearyou.resources.generated.resources.legal_privacy_policy
import id.nearyou.resources.generated.resources.legal_terms
import id.nearyou.resources.generated.resources.paywall_benefit_hide_distance
import id.nearyou.resources.generated.resources.paywall_benefit_no_ads
import id.nearyou.resources.generated.resources.paywall_benefit_radius
import id.nearyou.resources.generated.resources.paywall_benefit_search_edit
import id.nearyou.resources.generated.resources.paywall_benefit_unlimited
import id.nearyou.resources.generated.resources.paywall_benefit_username
import id.nearyou.resources.generated.resources.paywall_best_value
import id.nearyou.resources.generated.resources.paywall_cta_check_status
import id.nearyou.resources.generated.resources.paywall_disclosure
import id.nearyou.resources.generated.resources.paywall_per_day
import id.nearyou.resources.generated.resources.paywall_period_monthly
import id.nearyou.resources.generated.resources.paywall_period_weekly
import id.nearyou.resources.generated.resources.paywall_period_yearly
import id.nearyou.resources.generated.resources.paywall_purchase_error
import id.nearyou.resources.generated.resources.paywall_purchase_pending
import id.nearyou.resources.generated.resources.paywall_renewal_monthly
import id.nearyou.resources.generated.resources.paywall_renewal_weekly
import id.nearyou.resources.generated.resources.paywall_renewal_yearly
import id.nearyou.resources.generated.resources.paywall_restore
import id.nearyou.resources.generated.resources.paywall_restore_error
import id.nearyou.resources.generated.resources.paywall_restore_nothing
import id.nearyou.resources.generated.resources.paywall_restore_other_account
import id.nearyou.resources.generated.resources.paywall_restored
import id.nearyou.resources.generated.resources.paywall_savings
import id.nearyou.resources.generated.resources.paywall_subhead_chat_cap
import id.nearyou.resources.generated.resources.paywall_subhead_default
import id.nearyou.resources.generated.resources.paywall_subhead_edit
import id.nearyou.resources.generated.resources.paywall_subhead_like_cap
import id.nearyou.resources.generated.resources.paywall_subhead_post_cap
import id.nearyou.resources.generated.resources.paywall_subhead_radius
import id.nearyou.resources.generated.resources.paywall_subhead_reply_cap
import id.nearyou.resources.generated.resources.paywall_subhead_search
import id.nearyou.resources.generated.resources.paywall_subhead_timeline_cap
import id.nearyou.resources.generated.resources.paywall_title
import id.nearyou.resources.generated.resources.paywall_unavailable_body
import id.nearyou.resources.generated.resources.paywall_unavailable_title
import id.nearyou.resources.generated.resources.store_name_android
import id.nearyou.resources.generated.resources.store_name_ios
import id.nearyou.resources.generated.resources.username_premium_gate_body
import id.nearyou.resources.theme.rowMeta
import id.nearyou.resources.theme.rowSmall
import id.nearyou.resources.theme.rowText
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.getKoin
import org.koin.compose.koinInject

/** Test tags for the Robolectric screen test. */
const val PAYWALL_SCREEN_TAG: String = "paywall_screen"
const val PAYWALL_CTA_TAG: String = "paywall_cta"
const val PAYWALL_CLOSE_TAG: String = "paywall_close"
const val PAYWALL_UNCONFIGURED_TAG: String = "paywall_unconfigured"
const val PAYWALL_LOAD_FAILED_TAG: String = "paywall_load_failed"
const val PAYWALL_PENDING_TAG: String = "paywall_pending"
const val PAYWALL_RESTORE_TAG: String = "paywall_restore"
const val PAYWALL_RESTORED_TAG: String = "paywall_restored"

/**
 * The Premium paywall (mockup frame 17, the `mobile-paywall` capability). Navigation-free: it holds no
 * back-stack reference; the close affordance invokes [onClose]; a confirmed purchase, or "Lanjut" after a restore,
 * invokes [onPurchaseComplete] (the host pops). The route-scoped [PaywallViewModel] (resolved over the
 * vendor-free [PurchaseController] seam) loads the current offering → [PaywallUiState]; [entry] tailors
 * only the hero subheadline (the full offering always shows). Every string resolves via `stringResource`
 * and every color via `MaterialTheme` tokens (no literals); renders under `NearYouTheme` light + dark.
 */
@Composable
fun PaywallScreen(
    entry: PaywallEntry,
    onClose: () -> Unit,
    onPurchaseComplete: () -> Unit = onClose,
) {
    val controller = koinInject<PurchaseController>()
    // premium-entitlement-lifecycle: fail-safe resolution (the TimelineAds getOrNull idiom) so screen tests
    // that bind only the PurchaseController still compose.
    val koin = getKoin()
    val premiumEntitlement = remember(koin) { koin.getOrNull<PremiumEntitlementSession>() }
    val viewModel = viewModel { PaywallViewModel(controller, premiumEntitlement) }
    val state by viewModel.state.collectAsStateWithLifecycle()

    // One-shot return: when the purchase is confirmed, consume the flag and let the host pop.
    val succeeded = (state as? PaywallUiState.Content)?.purchaseSucceeded == true
    LaunchedEffect(succeeded) {
        if (succeeded) {
            viewModel.onReturnConsumed()
            onPurchaseComplete()
        }
    }

    Scaffold(
        modifier = Modifier.testTag(PAYWALL_SCREEN_TAG),
        topBar = {
            NearYouTopBar(
                navigationIcon = { CloseNavigationIcon(onClick = onClose, modifier = Modifier.testTag(PAYWALL_CLOSE_TAG)) },
                title = {},
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            when (val s = state) {
                PaywallUiState.Loading -> CircularProgressIndicator()
                PaywallUiState.Unconfigured -> UnconfiguredState(onClose = onClose)
                PaywallUiState.Restored -> RestoredState(onContinue = onPurchaseComplete)
                PaywallUiState.LoadFailed ->
                    ListErrorState(onRetry = viewModel::loadOfferings, testTag = PAYWALL_LOAD_FAILED_TAG)
                is PaywallUiState.Content ->
                    PaywallContent(
                        content = s,
                        entry = entry,
                        onSelectPeriod = viewModel::onSelectPeriod,
                        onSubscribe = viewModel::onSubscribe,
                        onRestore = viewModel::onRestore,
                    )
            }
        }
    }
}

@Composable
private fun UnconfiguredState(onClose: () -> Unit) {
    ListScrollableState(testTag = PAYWALL_UNCONFIGURED_TAG) {
        ListMessageContent(
            title = stringResource(Res.string.paywall_unavailable_title),
            message = stringResource(Res.string.paywall_unavailable_body),
            icon = Res.drawable.ic_workspace_premium,
            rings = true,
        ) {
            OutlinedButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(Res.string.cta_close), fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The subscription is back: nothing to buy is left on the page. */
@Composable
private fun RestoredState(onContinue: () -> Unit) {
    ListScrollableState(testTag = PAYWALL_RESTORED_TAG) {
        ListMessageContent(
            message = stringResource(Res.string.paywall_restored),
            icon = Res.drawable.ic_workspace_premium,
            rings = true,
            announced = true,
        ) {
            ListStateButton(text = stringResource(Res.string.cta_continue), onClick = onContinue)
        }
    }
}

/** What Premium is and the plans scroll; what the user agrees to (CTA, price, renewal) stays in view. */
@Composable
private fun PaywallContent(
    content: PaywallUiState.Content,
    entry: PaywallEntry,
    onSelectPeriod: (PaywallPeriod) -> Unit,
    onSubscribe: () -> Unit,
    onRestore: () -> Unit,
) {
    ScrollWithFooter(
        footerPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 8.dp),
        divided = true,
        footer = { PurchaseFooter(content = content, onSubscribe = onSubscribe) },
    ) {
        PaywallHero(entry = entry)
        BenefitsList()
        Column(
            modifier = Modifier.selectableGroup().padding(start = 16.dp, top = 20.dp, end = 16.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            content.cards.forEach { card ->
                PlanRow(card = card, selected = card.period == content.selectedPeriod, onClick = { onSelectPeriod(card.period) })
            }
        }
        // While a payment is pending, "Cek status pembayaran" looks the subscription up.
        if (!content.purchasePending) {
            RestoreButton(content = content, onRestore = onRestore, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
        LegalLinks(modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}

@Composable
private fun RestoreButton(
    content: PaywallUiState.Content,
    onRestore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TextButton(
        onClick = onRestore,
        enabled = !content.busy,
        modifier = modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp).testTag(PAYWALL_RESTORE_TAG),
    ) {
        if (content.restoreInProgress) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp))
        } else {
            Text(text = stringResource(Res.string.paywall_restore), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

/** The terms and the privacy policy: Apple asks for both in an app that sells subscriptions. */
@Composable
private fun LegalLinks(modifier: Modifier = Modifier) {
    val uriHandler = LocalUriHandler.current
    FlowRow(
        modifier = modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        listOf(Res.string.legal_terms to TERMS_URL, Res.string.legal_privacy_policy to PRIVACY_POLICY_URL).forEach { (name, url) ->
            TextButton(onClick = { uriHandler.openOrIgnore(url) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(
                    text = stringResource(name),
                    style = MaterialTheme.typography.rowSmall,
                    textDecoration = TextDecoration.Underline,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun PurchaseFooter(
    content: PaywallUiState.Content,
    onSubscribe: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (content.purchaseError) {
        PurchaseMessage(text = stringResource(Res.string.paywall_purchase_error), color = colors.error)
    } else if (content.purchasePending) {
        // Informational, not an error: the payment is processing / the entitlement is not active yet.
        PurchaseMessage(
            text = stringResource(Res.string.paywall_purchase_pending),
            color = colors.onSurfaceVariant,
            modifier = Modifier.testTag(PAYWALL_PENDING_TAG),
        )
    }
    restoreMessage(content.restoreResult)?.let { text ->
        val failed = content.restoreResult == RestoreResult.FAILED
        PurchaseMessage(text = text, color = if (failed) colors.error else colors.onSurfaceVariant)
    }
    Button(
        onClick = onSubscribe,
        enabled = !content.busy,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(PAYWALL_CTA_TAG),
    ) {
        if (content.purchaseInProgress) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp), color = colors.onPrimary)
        } else {
            val label =
                if (content.purchasePending) {
                    stringResource(Res.string.paywall_cta_check_status)
                } else {
                    stringResource(Res.string.cta_activate_premium)
                }
            Text(text = label, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
    content.cards.firstOrNull { it.period == content.selectedPeriod }?.let { card ->
        SmallPrint(text = renewalText(card), modifier = Modifier.padding(top = 8.dp))
    }
    SmallPrint(text = stringResource(Res.string.paywall_disclosure), modifier = Modifier.padding(top = 4.dp))
}

/** Why a restore brought nothing back. A restored one has a page of its own, a cancelled one says nothing. */
@Composable
private fun restoreMessage(result: RestoreResult?): String? =
    when (result) {
        RestoreResult.NOTHING_TO_RESTORE -> stringResource(Res.string.paywall_restore_nothing, storeName())
        RestoreResult.OTHER_ACCOUNT -> stringResource(Res.string.paywall_restore_other_account)
        RestoreResult.FAILED -> stringResource(Res.string.paywall_restore_error)
        RestoreResult.RESTORED, RestoreResult.CANCELLED, null -> null
    }

/** Comes into view when it appears: in a low window it stands below the button that was tapped. */
@Composable
private fun PurchaseMessage(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(text) { requester.bringIntoView() }
    Text(
        text = text,
        style = MaterialTheme.typography.rowMeta,
        color = color,
        textAlign = TextAlign.Center,
        modifier =
            modifier
                .bringIntoViewRequester(requester)
                .padding(bottom = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@Composable
private fun SmallPrint(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.rowSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = modifier,
    )
}

/** Price, period, automatic renewal and where to cancel: Google Play and Apple require these next to the CTA. */
@Composable
private fun renewalText(card: PaywallCardPricing): String {
    val text =
        when (card.period) {
            PaywallPeriod.WEEKLY -> Res.string.paywall_renewal_weekly
            PaywallPeriod.MONTHLY -> Res.string.paywall_renewal_monthly
            PaywallPeriod.YEARLY -> Res.string.paywall_renewal_yearly
        }
    return stringResource(text, card.localizedPrice, storeName())
}

@Composable
private fun storeName(): String = stringResource(if (devicePlatform == "ios") Res.string.store_name_ios else Res.string.store_name_android)

@Composable
private fun PaywallHero(entry: PaywallEntry) {
    val subhead: StringResource =
        when (entry) {
            PaywallEntry.LIKE_CAP -> Res.string.paywall_subhead_like_cap
            PaywallEntry.SEARCH_GATE -> Res.string.paywall_subhead_search
            // docs/03 § Premium Username Customization: the paywall opens with the canonical gate copy.
            PaywallEntry.USERNAME -> Res.string.username_premium_gate_body
            PaywallEntry.CHAT_CAP -> Res.string.paywall_subhead_chat_cap
            PaywallEntry.REPLY_CAP -> Res.string.paywall_subhead_reply_cap
            PaywallEntry.POST_CAP -> Res.string.paywall_subhead_post_cap
            PaywallEntry.EDIT_GATE -> Res.string.paywall_subhead_edit
            PaywallEntry.RADIUS_GATE -> Res.string.paywall_subhead_radius
            PaywallEntry.TIMELINE_CAP -> Res.string.paywall_subhead_timeline_cap
            // Deliberately generic: image upload is a Month-6 launch behind image_upload_enabled
            // (default false), and docs/01 + docs/03 § Paywall & Premium Disclosure forbid advertising it
            // before it ships — a photo-led headline would promise a feature the buyer may not get.
            PaywallEntry.IMAGE_ATTACH -> Res.string.paywall_subhead_default
        }
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, end = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(Res.drawable.ic_workspace_premium),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp),
        )
        Text(
            text = stringResource(Res.string.paywall_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp).semantics { heading() },
        )
        Text(
            text = stringResource(subhead),
            style = MaterialTheme.typography.rowText,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun BenefitsList() {
    val benefits =
        listOf(
            Res.string.paywall_benefit_unlimited,
            Res.string.paywall_benefit_radius,
            Res.string.paywall_benefit_hide_distance,
            Res.string.paywall_benefit_username,
            Res.string.paywall_benefit_search_edit,
            Res.string.paywall_benefit_no_ads,
        )
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 20.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        benefits.forEach { benefit ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(Res.drawable.ic_premium_star),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(benefit),
                    style = MaterialTheme.typography.rowText,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

/** One plan over the full width: the choice mark, name and saving, and at the end the price. */
@Composable
private fun PlanRow(
    card: PaywallCardPricing,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics { role = Role.RadioButton }.testTag(priceCardTag(card.period)),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.primaryContainer.copy(alpha = 0.45f).compositeOver(colors.surface) else colors.surface,
        contentColor = colors.onSurface,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 62.dp).padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val mark = if (selected) BorderStroke(6.dp, colors.primary) else BorderStroke(2.dp, colors.onSurfaceVariant)
            Spacer(Modifier.size(20.dp).border(mark, RoundedCornerShape(percent = 50)))
            // The price moves below the name when large text leaves no room for both; a name never breaks inside a word.
            FlowRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) { PlanName(card) }
                Column(horizontalAlignment = Alignment.End) { PlanPrice(card) }
            }
        }
    }
}

@Composable
private fun PlanName(card: PaywallCardPricing) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(periodLabel(card.period)),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Bold,
        )
        if (card.period == PaywallPeriod.YEARLY) {
            Text(
                text = stringResource(Res.string.paywall_best_value),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = colors.onPrimaryContainer,
                modifier =
                    Modifier
                        .background(colors.primaryContainer, RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
    }
    card.savingsPercent?.let { percent ->
        Text(
            text = stringResource(Res.string.paywall_savings, "$percent%"),
            style = MaterialTheme.typography.rowSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.primary,
        )
    }
    card.perDayMicros?.let { perDay ->
        Text(
            text = stringResource(Res.string.paywall_per_day, formatPriceMicros(perDay, card.currencyCode)),
            style = MaterialTheme.typography.rowSmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun PlanPrice(card: PaywallCardPricing) {
    Text(
        text = card.localizedPrice,
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Bold,
    )
    card.anchorMicros?.let { anchor ->
        Text(
            text = formatPriceMicros(anchor, card.currencyCode),
            style = MaterialTheme.typography.rowSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textDecoration = TextDecoration.LineThrough,
        )
    }
}

private fun priceCardTag(period: PaywallPeriod): String = "paywall_card_${period.name.lowercase()}"

private fun periodLabel(period: PaywallPeriod): StringResource =
    when (period) {
        PaywallPeriod.WEEKLY -> Res.string.paywall_period_weekly
        PaywallPeriod.MONTHLY -> Res.string.paywall_period_monthly
        PaywallPeriod.YEARLY -> Res.string.paywall_period_yearly
    }
