package maestro.cli.runner

import maestro.cli.CliError
import maestro.cli.engine.EngineDevice
import maestro.cli.engine.FlowPlan

/** Which devices `maestro test` runs on, of those an engine found. */
internal object TestDevices {

    private val PLATFORMS = listOf("Android", "iOS", "Web")

    /**
     * The devices to run on: those the user named in [asked], which may hold several, with commas between
     * them, or else every device that is up, of [platform] when one was given. Flows that all run in a browser
     * run in the browser, whatever was asked.
     *
     * A device is one that is up. A browser counts as that when [flows] has a flow for one: it is opened by the
     * flow that runs in it.
     */
    fun choose(devices: List<EngineDevice>, flows: List<FlowPlan.Flow>, asked: String?, platform: String?): List<EngineDevice> {
        val forBrowser = flows.count { it.url != null }
        val up = devices.filter { it.connected || (forBrowser > 0 && it.platform == "web") }

        val allForBrowser = flows.isNotEmpty() && forBrowser == flows.size
        val named = (if (allForBrowser) "chromium" else asked)
            .orEmpty()
            .split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }

        if (named.isNotEmpty()) {
            return named.map { id ->
                up.firstOrNull { it.id == id } ?: throw CliError("Device $id was requested, but it is not connected.")
            }
        }
        return up.filter { platform == null || it.platform.equals(known(platform), ignoreCase = true) }.distinctBy { it.id }
    }

    /** [platform] as Maestro writes it. Throws [CliError] for one there is not. */
    fun known(platform: String): String =
        PLATFORMS.firstOrNull { it.equals(platform, ignoreCase = true) }
            ?: throw CliError("Unknown platform: '$platform'. Must be one of: ${PLATFORMS.joinToString()}")
}
