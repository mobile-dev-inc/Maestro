package maestro.cli.device

import kotlinx.serialization.json.JsonObject
import maestro.cli.CliError
import maestro.cli.engine.DeviceStart
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.util.PrintUtils
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Starts a device with an engine, and does at the terminal what the engine leaves to a person: agreeing to
 * the installation of a system image, and watching it.
 */
internal object DeviceStarter {

    private const val INSTALL_MINUTES = 120L

    /**
     * Starts [device], one that the engine lists as not connected, or without one a device like the [options]
     * ask for, which are the engine's own. Returns what the engine calls the device once it is up. Throws
     * [CliError] when none came up.
     */
    fun start(engine: EngineApi, device: String? = null, options: JsonObject = JsonObject(emptyMap())): String {
        val first = ask(engine, device, options)
        first.deviceId?.let { return it }
        val missing = first.missing ?: throw CliError("The Maestro engine started no device")
        val byHand = missing.install.take(1).plus(missing.install.drop(1).map { "\"$it\"" }).joinToString(" ")

        PrintUtils.err("The required system image ${missing.systemImage} is not installed.")
        PrintUtils.message("Would you like to install it? y/n")
        val answer = readlnOrNull()?.lowercase()
        if (answer != "y" && answer != "yes") {
            throw CliError("To install the system image manually, you can run this command:\n$byHand")
        }

        PrintUtils.message("Attempting to install ${missing.systemImage} via Android SDK Manager...\n")
        val unable = CliError(
            "Unable to install required dependencies. You can install the system image manually by running this command:\n$byHand"
        )
        if (!install(missing.install)) throw unable
        // The engine looks again, and goes on from there.
        return ask(engine, device, options).deviceId ?: throw unable
    }

    private fun ask(engine: EngineApi, device: String?, options: JsonObject): DeviceStart = try {
        DeviceStart.ask(engine, device, options)
    } catch (e: EngineApiException) {
        throw CliError(e.message.orEmpty())
    }

    /** Runs the installation at the terminal, where it shows how far it is and asks what it has to ask. */
    private fun install(command: List<String>): Boolean {
        System.out.flush()
        val process = try {
            ProcessBuilder(command).inheritIO().start()
        } catch (e: IOException) {
            return false
        }
        if (!process.waitFor(INSTALL_MINUTES, TimeUnit.MINUTES)) {
            // The command may be a script, and the work then its child's.
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            return false
        }
        return process.exitValue() == 0
    }
}
