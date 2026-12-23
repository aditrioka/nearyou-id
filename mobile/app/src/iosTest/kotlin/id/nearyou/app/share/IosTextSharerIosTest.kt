package id.nearyou.app.share

import kotlinx.cinterop.ExperimentalForeignApi
import platform.UIKit.UIPopoverPresentationController
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * On an iPad the share menu is a popover, and UIKit throws when a popover has no anchor. The iPhone
 * simulator gives `UIActivityViewController` no popover controller, so this tests the anchoring itself;
 * `ReferralSourceGuardTest` pins that the sharer calls it before presenting.
 */
@OptIn(ExperimentalForeignApi::class)
class IosTextSharerIosTest {
    @Test
    fun popoverIsAnchoredToThePresentingView() {
        val view = UIView()
        val popover =
            UIPopoverPresentationController(
                presentedViewController = UIViewController(),
                presentingViewController = null,
            )

        popover.anchorTo(view)

        assertEquals(view, popover.sourceView)
        assertEquals(0uL, popover.permittedArrowDirections)
    }
}
