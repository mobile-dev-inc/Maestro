package maestro.cli.device

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.cli.CliError
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.EngineDevice
import maestro.cli.runner.TestDevices
import maestro.cli.util.EnvUtils
import maestro.cli.util.PrintUtils
import org.jline.jansi.Ansi.ansi

/**
 * Chooses the one device a command works on: the one the user named, or else the one that is up. Where none
 * is up, or more than one, it asks the person at the terminal which to start or to use.
 *
 * The devices are the engine's to find and to start. [options] are the engine's own: where it looks for
 * devices, and how it reaches one it starts. Not every engine starts devices, so [starter] can be another
 * engine than the one whose devices are listed.
 */
internal class DevicePicker(
    private val engine: EngineApi,
    private val options: JsonObject = JsonObject(emptyMap()),
    private val starter: EngineApi = engine,
) {

    /**
     * The device to work on. [asked] is the device the user named, and [platform] the platform they named,
     * which narrows the choice when they named no device.
     */
    fun pick(asked: String?, platform: String?): EngineDevice {
        val known = platform?.let(TestDevices::known)
        // A browser is not up before it is asked for.
        if (asked == BROWSER.id || known == "Web") return BROWSER
        if (asked != null) {
            return found().firstOrNull { it.connected && it.id.equals(asked, ignoreCase = true) }
                ?: throw CliError("Device with id $asked is not connected")
        }

        val up = up(known)
        return when (up.size) {
            0 -> start(known)
            1 -> up.single().also { println("Running on ${it.name}") }
            else -> choose(up, "Multiple running devices detected. Choose a device to run on.")
        }
    }

    /** The devices that are up, of [platform] when one is given, in the order the engine finds them. */
    fun up(platform: String?): List<EngineDevice> =
        found().filter { it.connected && (platform == null || it.platform.equals(platform, ignoreCase = true)) }

    /**
     * Has the person start a device, as none is up: one like those of Maestro Cloud, or one of those there are.
     * [platform] narrows the choice. Throws [CliError] when they start none.
     */
    fun start(platform: String?): EngineDevice {
        if (EnvUtils.isWSL()) {
            throw CliError(
                "No running emulator found. Start an emulator manually and try again.\n" +
                    "For setup info checkout: https://maestro.mobile.dev/getting-started/installing-maestro/windows"
            )
        }

        PrintUtils.message("No running devices found. Launch a device manually or select a number from the options below:\n")
        PrintUtils.message("[1] Start or create a Maestro recommended device\n[2] List existing devices\n[3] Quit")
        return when (readlnOrNull()?.lowercase()?.trim()) {
            "1" -> {
                clearConsole()
                PrintUtils.message("Please specify a device platform [android, ios, web]:")
                val chosen = platform
                    ?: readlnOrNull()?.trim()?.let(TestDevices::known)
                    ?: throw CliError("Please specify a platform")
                if (chosen == "Web") return BROWSER
                launching(chosen)
                val id = DeviceStarter.start(starter, options = JsonObject(options + buildJsonObject { put("platform", chosen.lowercase()) }))
                // As the engine lists it, now that it is up.
                found().firstOrNull { it.id == id } ?: up(id, name = id, platform = chosen.lowercase())
            }
            "2" -> {
                clearConsole()
                // A browser is opened by what runs in it, and is none to start.
                val startable = found().filter {
                    !it.connected && it.platform != BROWSER.platform && (platform == null || it.platform.equals(platform, ignoreCase = true))
                }
                if (startable.isEmpty()) throw CliError("No devices available. To proceed, either install Android SDK or Xcode.")
                val device = choose(startable, "Choose a device to boot and run on.")
                launching(TestDevices.known(device.platform))
                up(DeviceStarter.start(starter, device = device.id, options = options), device.name, device.platform, device)
            }
            else -> throw CliError("Please either start a device manually or via running maestro start-device to proceed running your flows")
        }
    }

    private fun found(): List<EngineDevice> = try {
        EngineDevice.list(engine, options)
    } catch (e: EngineApiException) {
        throw CliError(e.message.orEmpty())
    }

    /** A device the engine started, which it now calls [id]: what it was [listed] as before it was up, where it was. */
    private fun up(id: String, name: String, platform: String, listed: EngineDevice? = null) = EngineDevice(
        id = id,
        name = name,
        platform = platform,
        type = listed?.type.orEmpty(),
        connected = true,
        model = listed?.model.orEmpty(),
        os = listed?.os.orEmpty(),
    )

    private fun launching(platform: String) {
        PrintUtils.message(if (platform == "iOS") "Launching iOS simulator..." else "Launching Android emulator...")
    }

    /** Lists [devices] by platform, each with a number, and returns the one whose number the person enters. */
    private fun choose(devices: List<EngineDevice>, what: String): EngineDevice {
        var number = 0
        val numbered = ArrayList<EngineDevice>()
        devices.groupBy { TestDevices.known(it.platform) }.forEach { (platform, ofPlatform) ->
            println(platform)
            println()
            ofPlatform.forEach { device ->
                numbered += device
                println(ansi().render("[").fgCyan().render("${++number}").fgDefault().render("] ${device.name}"))
            }
            println()
        }
        println(what)
        println()
        println("Enter a number from the list above:")
        println()

        while (true) {
            // With nobody there to enter one, there is no asking again.
            val entered = readlnOrNull() ?: throw CliError("No device was chosen. Name one with --device <id>.")
            numbered.getOrNull((entered.trim().toIntOrNull() ?: 0) - 1)?.let { return it }
            println()
            println("Enter a number from the list above:")
        }
    }

    private fun clearConsole() {
        print("\u001b[H\u001b[2J")
        System.out.flush()
    }

    companion object {
        /** The browser, which is not up until something runs in it, and is asked for by its name or its platform. */
        val BROWSER = EngineDevice(
            id = "chromium",
            name = "Chromium Web Browser",
            platform = "web",
            type = "browser",
            connected = false,
            model = "chromium",
            os = "default",
        )
    }
}
