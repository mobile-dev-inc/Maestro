package dev.mobile.maestro.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * An accessibility service that does nothing.
 *
 * Chrome 158 and later build a page's accessibility tree only when a real accessibility
 * service is enabled. The UiAutomation connection Maestro reads the hierarchy through does not
 * count, so without this service a page opened in Chrome shows no content to Maestro.
 *
 * The host enables this service once a run reaches Chrome, until the run ends (see
 * `AndroidAccessibilityServiceSwitch`). Its config
 * requests no events, so Chrome does not mistake it for a password manager and limit the
 * tree to form controls.
 */
class MaestroAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit
}
