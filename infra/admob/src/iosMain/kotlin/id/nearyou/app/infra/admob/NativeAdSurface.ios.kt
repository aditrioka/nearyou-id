@file:OptIn(ExperimentalForeignApi::class)

package id.nearyou.app.infra.admob

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.UIKitView
import cocoapods.Google_Mobile_Ads_SDK.GADNativeAd
import cocoapods.Google_Mobile_Ads_SDK.GADNativeAdView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.NSLayoutConstraint
import platform.UIKit.NSTextAlignmentNatural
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
import platform.UIKit.setContentCompressionResistancePriority
import platform.UIKit.setContentEdgeInsets
import platform.UIKit.systemLayoutSizeFittingSize
import platform.UIKit.topAnchor
import platform.UIKit.trailingAnchor
import platform.UIKit.translatesAutoresizingMaskIntoConstraints
import platform.UIKit.widthAnchor

@Composable
actual fun NativeAdSurface(
    content: NativeAdContent,
    style: NativeAdStyle,
    modifier: Modifier,
) {
    val nativeAd = content.handle as? GADNativeAd
    val textScale = with(LocalDensity.current) { 1.sp.toDp().value.toDouble() }
    // Compose gives a UIKit view the size it asks for, never the view's own, so the row measures itself.
    BoxWithConstraints(modifier) {
        val width = maxWidth.value.toDouble()
        key(content) {
            val row = remember { NativeAdRow() }
            var height by remember { mutableStateOf(0.dp) }
            UIKitView(
                modifier = Modifier.fillMaxWidth().height(height),
                factory = {
                    val frame = if (nativeAd == null) UIView() else GADNativeAdView().apply { register(row) } as UIView
                    frame.fillWith(row.view)
                    frame
                },
                update = { frame ->
                    row.show(content, nativeAd, style, textScale)
                    height = row.heightAt(width).dp
                    // Registers the asset views with the SDK: impression and click tracking on the live ad.
                    if (nativeAd != null) (frame as GADNativeAdView).nativeAd = nativeAd
                },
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

    fun heightAt(width: Double): Double =
        view
            .systemLayoutSizeFittingSize(
                CGSizeMake(width, 0.0),
                withHorizontalFittingPriority = UILayoutPriorityRequired,
                verticalFittingPriority = UILayoutPriorityFittingSizeLevel,
            ).useContents { height }
}

private fun Color.toUIColor(): UIColor =
    UIColor(red = red.toDouble(), green = green.toDouble(), blue = blue.toDouble(), alpha = alpha.toDouble())
