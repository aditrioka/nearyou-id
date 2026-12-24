@file:OptIn(ExperimentalForeignApi::class)

package id.nearyou.app.infra.admob

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import cocoapods.Google_Mobile_Ads_SDK.GADNativeAd
import cocoapods.Google_Mobile_Ads_SDK.GADNativeAdView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.NSTextAlignmentNatural
import platform.UIKit.UIAccessibilityTraitButton
import platform.UIKit.UIButton
import platform.UIKit.UIButtonTypeSystem
import platform.UIKit.UIColor
import platform.UIKit.UIControlStateNormal
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.UIFont
import platform.UIKit.UIImageView
import platform.UIKit.UILabel
import platform.UIKit.UILayoutConstraintAxisHorizontal
import platform.UIKit.UILayoutConstraintAxisVertical
import platform.UIKit.UILayoutPriorityDefaultLow
import platform.UIKit.UILayoutPriorityFittingSizeLevel
import platform.UIKit.UILayoutPriorityRequired
import platform.UIKit.UIStackView
import platform.UIKit.UIStackViewAlignmentLeading
import platform.UIKit.UIStackViewAlignmentTop
import platform.UIKit.UIView
import platform.UIKit.UIViewContentMode
import platform.UIKit.bottomAnchor
import platform.UIKit.heightAnchor
import platform.UIKit.leadingAnchor
import platform.UIKit.setAccessibilityTraits
import platform.UIKit.setContentCompressionResistancePriority
import platform.UIKit.setContentEdgeInsets
import platform.UIKit.systemLayoutSizeFittingSize
import platform.UIKit.topAnchor
import platform.UIKit.trailingAnchor
import platform.UIKit.translatesAutoresizingMaskIntoConstraints
import platform.UIKit.widthAnchor
import kotlin.math.ceil

@Composable
actual fun NativeAdSurface(
    content: NativeAdContent,
    style: NativeAdStyle,
    modifier: Modifier,
) {
    val nativeAd = content.handle as? GADNativeAd
    val textScale = with(LocalDensity.current) { 1.sp.toDp().value.toDouble() }
    BoxWithConstraints(modifier) {
        val width = maxWidth.value.toDouble()
        key(content) {
            val row = remember { NativeAdRow() }
            // Compose gives a UIKit view the size it asks for, never the view's own, so the row is filled and measured first.
            val height =
                remember(style, textScale, width) {
                    row.show(content, nativeAd, style, textScale)
                    row.heightAt(width)
                }
            UIKitView(
                modifier = Modifier.fillMaxWidth().height(height.dp),
                factory = {
                    val frame = if (nativeAd == null) UIView() else GADNativeAdView().apply { register(row) } as UIView
                    frame.fillWith(row.view)
                    frame
                },
                update = { frame ->
                    frame.backgroundColor = style.background.toUIColor()
                    if (nativeAd != null) {
                        // The SDK expects every asset inside the view when it gets the ad; Compose sizes the view later.
                        frame.setFrame(CGRectMake(0.0, 0.0, width, height))
                        frame.layoutIfNeeded()
                        // Registers the asset views with the SDK: impression and click tracking on the live ad.
                        (frame as GADNativeAdView).nativeAd = nativeAd
                    }
                },
                // Compose hides a UIKit view from VoiceOver unless asked.
                properties = UIKitInteropProperties(isNativeAccessibilityEnabled = true),
            )
        }
    }
}

private fun GADNativeAdView.register(row: NativeAdRow) {
    iconView = row.icon
    headlineView = row.headline
    bodyView = row.body
    callToActionView = row.action
}

private fun UIView.fillWith(
    child: UIView,
    vertically: Double = 0.0,
) {
    addSubview(child)
    child.translatesAutoresizingMaskIntoConstraints = false
    NSLayoutConstraint.activateConstraints(
        listOf(
            child.topAnchor.constraintEqualToAnchor(topAnchor, constant = vertically),
            child.leadingAnchor.constraintEqualToAnchor(leadingAnchor),
            child.trailingAnchor.constraintEqualToAnchor(trailingAnchor),
        ),
    )
}

/** Just under required: a stack view shrinks a hidden view to nothing, and two required sizes would conflict. */
private fun NSLayoutConstraint.activateUnlessHidden() {
    priority = UILayoutPriorityRequired - 1
    active = true
}

private class NativeAdRow {
    val icon = UIImageView()
    val headline = UILabel()
    val body = UILabel()
    val action: UIButton = UIButton.buttonWithType(UIButtonTypeSystem)
    private val label = UILabel()
    private val pill = UIView()
    val view: UIStackView

    init {
        icon.contentMode = UIViewContentMode.UIViewContentModeScaleAspectFill
        icon.clipsToBounds = true
        icon.layer.cornerRadius = 10.0
        for (side in listOf(icon.widthAnchor, icon.heightAnchor)) side.constraintEqualToConstant(40.0).activateUnlessHidden()

        // A long headline gives way to the label.
        headline.setContentCompressionResistancePriority(UILayoutPriorityDefaultLow, forAxis = UILayoutConstraintAxisHorizontal)
        val headlineLine = UIStackView(arrangedSubviews = listOf(headline, label))
        headlineLine.spacing = 4.0

        body.numberOfLines = 0
        body.textAlignment = NSTextAlignmentNatural
        // A pill of 36 pt in a target of 48 pt.
        pill.userInteractionEnabled = false
        pill.layer.cornerRadius = 18.0
        pill.layer.borderWidth = 1.0
        action.fillWith(pill, vertically = 6.0)
        pill.bottomAnchor.constraintEqualToAnchor(action.bottomAnchor, constant = -6.0).active = true
        // The SDK handles the tap, and only when the view itself takes none; VoiceOver would call that a dimmed button.
        action.userInteractionEnabled = false
        action.setAccessibilityTraits(UIAccessibilityTraitButton)
        action.setContentEdgeInsets(UIEdgeInsetsMake(0.0, 16.0, 0.0, 16.0))
        action.heightAnchor.constraintGreaterThanOrEqualToConstant(48.0).activateUnlessHidden()

        val column = UIStackView(arrangedSubviews = listOf(headlineLine, body, action))
        column.axis = UILayoutConstraintAxisVertical
        column.alignment = UIStackViewAlignmentLeading
        // The SDK puts its AdChoices icon in the top right corner.
        headlineLine.trailingAnchor.constraintLessThanOrEqualToAnchor(column.trailingAnchor, constant = -24.0).active = true

        view = UIStackView(arrangedSubviews = listOf(icon, column))
        view.spacing = 10.0
        view.alignment = UIStackViewAlignmentTop
    }

    fun show(
        content: NativeAdContent,
        ad: GADNativeAd?,
        style: NativeAdStyle,
        textScale: Double,
    ) {
        icon.image = ad?.icon?.image
        icon.hidden = icon.image == null
        headline.text = content.headline
        label.text = "· ${style.label}"
        body.text = content.body
        body.hidden = content.body.isNullOrEmpty()
        action.setTitle(content.callToAction, forState = UIControlStateNormal)
        action.hidden = content.callToAction.isNullOrEmpty()

        headline.font = UIFont.boldSystemFontOfSize(15 * textScale)
        label.font = headline.font
        body.font = UIFont.systemFontOfSize(15 * textScale)
        action.titleLabel?.font = UIFont.boldSystemFontOfSize(14 * textScale)
        for (text in listOf(headline, body)) text.textColor = style.text.toUIColor()
        label.textColor = style.accent.toUIColor()
        action.setTitleColor(style.text.toUIColor(), forState = UIControlStateNormal)
        pill.layer.borderColor = style.outline.toUIColor().CGColor
    }

    fun heightAt(width: Double): Double {
        // Without this the label keeps the line breaks of its first layout, in a view that has no width yet.
        body.preferredMaxLayoutWidth = if (icon.hidden) width else width - 50.0
        return view
            .systemLayoutSizeFittingSize(
                CGSizeMake(width, 0.0),
                withHorizontalFittingPriority = UILayoutPriorityRequired,
                verticalFittingPriority = UILayoutPriorityFittingSizeLevel,
            ).useContents { ceil(height) }
    }
}

private fun Color.toUIColor(): UIColor =
    UIColor(red = red.toDouble(), green = green.toDouble(), blue = blue.toDouble(), alpha = alpha.toDouble())
