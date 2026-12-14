package maestro.cli.command

import maestro.cli.CliError
import maestro.cli.cloud.Platform
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.EngineDevice
import maestro.cli.util.PrintUtils
import maestro.cli.view.bold
import maestro.cli.view.cyan
import maestro.cli.view.faint
import picocli.CommandLine
import java.util.concurrent.Callable

/** `list-devices`: the devices the engine finds on this machine, by platform and by kind of device. */
@CommandLine.Command(
    name = "list-devices",
    description = ["List local devices available, grouped by platform"],
)
internal class ListDevicesCommand(private val engine: Engine) : Callable<Int> {

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Option(
        names = ["--platform"],
        description = ["Filter by platform: android, ios, web"],
    )
    var platform: String? = null

    override fun call(): Int {
        val platformFilter = platform?.let { input ->
            Platform.fromString(input)
        }

        println("Showing local devices. Use 'maestro list-cloud-devices' to list devices available on Maestro Cloud.".faint())
        println()

        PrintUtils.info("Local Devices", bold = true)
        println("─".repeat(SEPARATOR_WIDTH))

        val devices = try {
            EngineApi(engine).use { engineApi -> EngineDevice.list(engineApi) }
        } catch (e: EngineApiException) {
            throw CliError(e.message.orEmpty())
        }
        val platforms = if (platformFilter != null) listOf(platformFilter) else Platform.entries
        val sections = platforms.map { p -> p to devices.filter { it.platform.equals(p.name, ignoreCase = true) }.groupedByModel() }
            .filter { it.second.isNotEmpty() }

        if (sections.isEmpty()) {
            println("No devices found")
            return 0
        }

        sections.forEachIndexed { idx, (p, groups) ->
            if (idx > 0) println()
            printSection(p, groups)
        }

        return 0
    }

    private data class DeviceGroup(
        val model: String,
        val osList: List<String>,
    )

    private fun List<EngineDevice>.groupedByModel(): List<DeviceGroup> {
        val groups = LinkedHashMap<String, MutableList<String>>()
        for (device in this) {
            if (device.model.isEmpty()) continue
            val osList = groups.getOrPut(device.model) { mutableListOf() }
            if (device.os.isNotEmpty() && device.os !in osList) {
                osList.add(device.os)
            }
        }
        return groups.map { (model, osList) -> DeviceGroup(model, osList) }
    }

    private fun printSection(platform: Platform, groups: List<DeviceGroup>) {
        println(platform.description.bold())

        val modelW = groups.maxOf { it.model.length }

        for (g in groups) {
            val osLine = g.osList.joinToString(", ")
            println(row(g.model.cyan().padEnd(modelW + ansiExtra(g.model.cyan())), osLine))
        }
    }

    private fun row(vararg cols: String) = "  " + cols.joinToString("   ")

    private fun ansiExtra(s: String) = s.length - s.replace(ANSI_RE, "").length

    companion object {
        private val ANSI_RE = Regex("\u001B\\[[\\d;]*[^\\d;]")
        private const val SEPARATOR_WIDTH = 53
    }
}
