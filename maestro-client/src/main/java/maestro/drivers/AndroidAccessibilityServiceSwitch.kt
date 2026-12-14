package maestro.drivers

import org.slf4j.LoggerFactory

/**
 * Enables the driver's own accessibility service for the duration of a run, and puts the
 * device's accessibility settings back afterwards.
 *
 * Chrome 158 and later expose a page's content only when a real accessibility service is
 * enabled; the UiAutomation connection Maestro reads the hierarchy through is not counted.
 * Enabling `MaestroAccessibilityService`, which does nothing, satisfies that check.
 *
 * Apps under test can detect an enabled service, and some, such as banking apps, refuse to run
 * while one is on. So the service is enabled only once Chrome appears on screen, and stays on
 * until the run ends: turning it off when Chrome leaves would come too late, because the next
 * app checks for services as it resumes, before Maestro sees it. Chrome notices a service
 * enabled after it started, so it need not be restarted.
 *
 * Only Maestro's service is enabled while the run lasts. This keeps the behaviour Maestro had
 * when UiAutomation suppressed every service: a screen reader the user left on does not
 * intercept the run's gestures. The user's own services come back on [restore].
 */
internal class AndroidAccessibilityServiceSwitch(private val shell: (String) -> String) {

    private data class Saved(val enabledServices: String?, val accessibilityEnabled: String?)

    private var saved: Saved? = null
    private var attempted = false

    /**
     * Enables the service the first time [hierarchy], the driver's XML dump, shows Chrome and
     * Chrome is the app in front. Returns true if it did so on this call, in which case the dump
     * was taken without the page's content and is worth taking again.
     */
    fun enableIfShowsChrome(hierarchy: String): Boolean {
        if (attempted || !showsChrome(hierarchy) || !chromeIsInFront()) return false
        enable()
        return true
    }

    /**
     * The hierarchy alone is not enough: just after another app is launched over Chrome, Chrome's
     * window is still in it, and enabling the service then would expose it to that app. The
     * resumed activity changes as soon as the launch starts.
     */
    private fun chromeIsInFront(): Boolean {
        val resumed = try {
            shell("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity'")
        } catch (e: Exception) {
            LOGGER.warn("Could not read the resumed activity; going by the view hierarchy", e)
            return true
        }
        // Output in an unknown format says nothing either way, so go by the hierarchy.
        return resumed.isBlank() || CHROME_PACKAGES.any { "$it/" in resumed }
    }

    private fun enable() {
        // Once only, so a device that refuses the settings is not asked again on every fetch.
        attempted = true
        try {
            // Saved before the first write, so a failure part-way still leaves restore() able to undo
            // whatever was written.
            val current = read(ENABLED_SERVICES)
            saved = Saved(
                enabledServices = withoutMaestro(current),
                accessibilityEnabled = read(ACCESSIBILITY_ENABLED),
            )
            if (current != withoutMaestro(current)) {
                // An earlier run ended without restoring, and installing the driver since then
                // killed the service. Writing the same value again is no change to Android, which
                // would leave it dead, so clear the setting first.
                shell("settings delete secure $ENABLED_SERVICES")
            }
            shell("settings put secure $ENABLED_SERVICES $SERVICE")
            shell("settings put secure $ACCESSIBILITY_ENABLED 1")
        } catch (e: Exception) {
            // Not fatal: everything but web content in Chrome 158+ still works without it.
            LOGGER.warn("Could not enable Maestro's accessibility service; Chrome 158+ page content will not be visible", e)
        }
    }

    fun restore() {
        val previous = saved ?: return
        saved = null
        try {
            write(ENABLED_SERVICES, previous.enabledServices)
            write(ACCESSIBILITY_ENABLED, previous.accessibilityEnabled)
        } catch (e: Exception) {
            LOGGER.warn("Could not restore the device's accessibility settings", e)
        }
    }

    // `settings get` prints "null" for a setting that was never written.
    private fun read(key: String): String? =
        shell("settings get secure $key").trim().takeUnless { it.isEmpty() || it == "null" }

    private fun write(key: String, value: String?) {
        if (value == null) {
            shell("settings delete secure $key")
        } else {
            shell("settings put secure $key '$value'")
        }
    }

    companion object {
        private val LOGGER = LoggerFactory.getLogger(AndroidAccessibilityServiceSwitch::class.java)

        private const val ENABLED_SERVICES = "enabled_accessibility_services"
        private const val ACCESSIBILITY_ENABLED = "accessibility_enabled"

        const val SERVICE = "dev.mobile.maestro/dev.mobile.maestro.accessibility.MaestroAccessibilityService"
        private const val SERVICE_SHORT = "dev.mobile.maestro/.accessibility.MaestroAccessibilityService"

        private val CHROME_PACKAGES = listOf(
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
        )

        /** Whether [hierarchy] includes a Chrome window. */
        fun showsChrome(hierarchy: String): Boolean = CHROME_PACKAGES.any { "package=\"$it\"" in hierarchy }

        /** Whether [hierarchy] includes a web page's accessibility tree, which Chrome roots in a WebView node. */
        fun showsWebContent(hierarchy: String): Boolean = "class=\"android.webkit.WebView\"" in hierarchy

        /**
         * Drops Maestro's own service from a saved list, so a run that ended without restoring
         * does not make the next run treat Maestro's service as one the user enabled.
         */
        internal fun withoutMaestro(services: String?): String? =
            services
                ?.split(':')
                ?.filter { it.isNotBlank() && it != SERVICE && it != SERVICE_SHORT }
                ?.joinToString(":")
                ?.ifEmpty { null }
    }
}
