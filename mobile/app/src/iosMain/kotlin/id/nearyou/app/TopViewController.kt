package id.nearyou.app

import platform.UIKit.UIApplication
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow

/**
 * Walk from the key window's root view controller down the presented-VC chain to the topmost
 * presenter: the host for the Google Sign-In sheet, the photo picker and the share menu. Main thread only.
 */
internal fun topViewController(): UIViewController? {
    val windows = UIApplication.sharedApplication.windows
    val keyWindow =
        windows.firstOrNull { (it as? UIWindow)?.isKeyWindow() == true } as? UIWindow
            ?: windows.firstOrNull() as? UIWindow
    var top = keyWindow?.rootViewController
    while (top?.presentedViewController != null) {
        top = top.presentedViewController
    }
    return top
}
