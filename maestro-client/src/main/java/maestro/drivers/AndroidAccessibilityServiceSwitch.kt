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
 * Only Maestro's service is enabled while the run lasts. This keeps the behaviour Maestro had
 * when UiAutomation suppressed every service: a screen reader the user left on does not
 * intercept the run's gestures. The user's own services come back on [restore].
 */
internal class AndroidAccessibilityServiceSwitch(private val shell: (String) -> String) {

    private data class Saved(val enabledServices: String?, val accessibilityEnabled: String?)

    private var saved: Saved? = null

    fun enable() {
        try {
            // Saved before the first write, so a failure part-way still leaves restore() able to undo
            // whatever was written.
            saved = Saved(
                enabledServices = withoutMaestro(read(ENABLED_SERVICES)),
                accessibilityEnabled = read(ACCESSIBILITY_ENABLED),
            )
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
