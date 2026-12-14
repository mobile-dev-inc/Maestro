package maestro.cli.command

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import maestro.cli.CliError
import maestro.cli.device.DevicePicker
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.Engines
import maestro.cli.runner.TestOutput
import picocli.CommandLine
import java.util.concurrent.Callable

/**
 * `maestro hierarchy3`: prints what is on a device's screen, as Maestro 3 reads it.
 *
 * A screen belongs to no workspace, so nothing says which version of Maestro to read it with. `hierarchy`
 * asks Maestro 2 and this command asks Maestro 3. The text that comes back is the engine's own and is
 * printed as it is.
 */
@CommandLine.Command(
    name = "hierarchy3",
    description = [
        "Print out what is on the screen of the connected device, as Maestro 3 reads it"
    ]
)
internal class Hierarchy3Command(private val engines: Engines) : Callable<Int>, ChoosesEngine {

    @CommandLine.ParentCommand
    private var parent: MaestroCommand? = null

    @CommandLine.Mixin
    var disableANSIMixin: DisableAnsiMixin? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    override fun engine(): Engine = engines.maestro3("`maestro hierarchy3` reads the screen with Maestro 3")

    override fun call(): Int {
        val engine = engine()
        // The engines keep their logs where a run of flows keeps its files, as `hierarchy` does.
        val logs = TestOutput(debugOutput = null, flatten = false).logs
        EngineApi(engine, logs, parent?.verbose == true).use { api ->
            // A device that has to be started is started by Maestro 2.
            EngineApi(engines.maestro2, logs, parent?.verbose == true).use { starter ->
                try {
                    val device = hierarchyDevice(parent, DevicePicker(api, starter = starter))
                    print(api.call("hierarchy", buildJsonObject { put("device", device) }).getValue("hierarchy").jsonPrimitive.content)
                    System.out.flush()
                } catch (e: EngineApiException) {
                    throw CliError(e.message.orEmpty())
                }
            }
        }
        return 0
    }
}
