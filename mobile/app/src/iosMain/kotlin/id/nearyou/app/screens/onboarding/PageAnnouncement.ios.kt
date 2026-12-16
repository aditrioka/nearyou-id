package id.nearyou.app.screens.onboarding

import platform.UIKit.UIAccessibilityPageScrolledNotification
import platform.UIKit.UIAccessibilityPostNotification

internal actual fun announcePage(title: String) = UIAccessibilityPostNotification(UIAccessibilityPageScrolledNotification, title)
