package id.nearyou.app.infra.admob

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView

@Composable
actual fun NativeAdSurface(
    content: NativeAdContent,
    style: NativeAdStyle,
    modifier: Modifier,
) {
    val nativeAd = content.handle as? NativeAd
    // The view around the row depends on the ad, and only `factory` can choose it.
    key(content) {
        AndroidView(
            modifier = modifier,
            factory = { context ->
                val row = NativeAdRow(context)
                val frame = if (nativeAd == null) FrameLayout(context) else NativeAdView(context).apply { register(row) }
                frame.apply {
                    addView(row)
                    tag = row
                }
            },
            update = { frame ->
                (frame.tag as NativeAdRow).show(content, nativeAd, style)
                // Registers the asset views with the SDK: impression and click tracking on the live ad.
                if (nativeAd != null) (frame as NativeAdView).setNativeAd(nativeAd)
            },
        )
    }
}

private fun NativeAdView.register(row: NativeAdRow) {
    iconView = row.icon
    headlineView = row.headline
    bodyView = row.body
    callToActionView = row.action
}

@SuppressLint("ViewConstructor")
private class NativeAdRow(context: Context) : LinearLayout(context) {
    val icon = ImageView(context)
    val headline = text(bold = true)
    val body = text()
    val action = Button(context)
    private val label = text(bold = true)

    init {
        icon.scaleType = ImageView.ScaleType.CENTER_CROP
        icon.clipToOutline = true
        icon.outlineProvider =
            object : ViewOutlineProvider() {
                override fun getOutline(
                    view: View,
                    outline: Outline,
                ) = outline.setRoundRect(0, 0, view.width, view.height, dp(10).toFloat())
            }
        addView(icon, LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) })

        for (line in listOf(headline, label)) line.maxLines = 1
        headline.ellipsize = TextUtils.TruncateAt.END
        // The weight only takes width away: the line is as wide as its texts, so there is none to give.
        val headlineLine = LinearLayout(context)
        headlineLine.addView(headline, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
        headlineLine.addView(label, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(4) })

        action.isAllCaps = false
        action.textSize = 14f
        action.typeface = Typeface.DEFAULT_BOLD
        action.stateListAnimator = null
        action.minWidth = 0
        action.minimumWidth = 0
        // A pill of 36 dp in a target of 48 dp.
        action.minHeight = dp(48)
        action.minimumHeight = dp(48)

        val column = LinearLayout(context).apply { orientation = VERTICAL }
        // The SDK puts its AdChoices icon in the top right corner.
        column.addView(headlineLine, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(24) })
        column.addView(body, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        column.addView(action, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(column, LayoutParams(0, WRAP_CONTENT, 1f))
    }

    fun show(
        content: NativeAdContent,
        ad: NativeAd?,
        style: NativeAdStyle,
    ) {
        icon.setImageDrawable(ad?.icon?.drawable)
        icon.visibility = if (icon.drawable == null) GONE else VISIBLE
        headline.text = content.headline
        label.text = "· ${style.label}"
        body.text = content.body
        action.text = content.callToAction
        for (view in listOf(body, action)) view.visibility = if (view.text.isNullOrEmpty()) GONE else VISIBLE
        for (view in listOf(headline, body, action)) view.setTextColor(style.text.toArgb())
        label.setTextColor(style.accent.toArgb())
        val pill =
            GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), style.outline.toArgb())
            }
        action.background = InsetDrawable(pill, 0, dp(6), 0, dp(6))
        action.setPadding(dp(16), 0, dp(16), 0)
    }

    private fun text(bold: Boolean = false) =
        TextView(context).apply {
            textSize = 15f
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
