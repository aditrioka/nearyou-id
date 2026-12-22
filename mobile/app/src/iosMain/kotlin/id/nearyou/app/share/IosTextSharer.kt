package id.nearyou.app.share

import id.nearyou.app.topViewController
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIPopoverPresentationController
import platform.UIKit.UIView
import platform.UIKit.popoverPresentationController

/** iOS [TextSharer]: `UIActivityViewController`, presented from the top view controller. */
class IosTextSharer : TextSharer {
    override fun share(text: String) {
        val presenter = topViewController() ?: return
        val menu = UIActivityViewController(activityItems = listOf(text), applicationActivities = null)
        menu.popoverPresentationController?.anchorTo(presenter.view)
        presenter.presentViewController(menu, animated = true, completion = null)
    }
}

/**
 * On an iPad the share menu is a popover, and UIKit throws when a popover has no anchor. `sourceRect`
 * stays unset, so the popover follows [view] when the iPad rotates.
 */
internal fun UIPopoverPresentationController.anchorTo(view: UIView) {
    sourceView = view
    permittedArrowDirections = 0uL
}
