package maestro.cli.command

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.cli.CliError
import maestro.cli.device.DeviceStarter
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineOnly
import maestro.cli.runner.TestDevices
import maestro.cli.runner.TestOutput
import maestro.cli.util.EnvUtils
import picocli.CommandLine
import java.util.concurrent.Callable

/**
 * `maestro start-device`: starts a simulator, an emulator or a browser like the one asked for, and makes it
 * first when there is none.
 *
 * The engine does that. The client hands it what the user asked for, by the names the Maestro 2 engine has
 * for it, and asks the user what the engine leaves to a person (see [DeviceStarter]).
 */
@CommandLine.Command(
    name = "start-device",
    description = [
        "Starts or creates an iOS Simulator or Android Emulator similar to the ones in Maestro Cloud"
    ]
)
@EngineOnly(Engine.MAESTRO_2)
internal class StartDeviceCommand(private val engine: Engine) : Callable<Int> {

    @CommandLine.ParentCommand
    private var parent: MaestroCommand? = null

    @CommandLine.Mixin
    var showHelpMixin: ShowHelpMixin? = null

    @CommandLine.Option(
        order = 0,
        names = ["--platform"],
        required = true,
        description = ["Platforms: android, ios, web"],
    )
    lateinit var platform: String

    @CommandLine.Option(
        order = 1,
        hidden = true,
        names = ["--os-version"],
        description = ["OS version to use:", "iOS: 16, 17, 18, 26", "Android: 28, 29, 30, 31, 33, 34"],
    )
    var osVersion: String? = null

    @CommandLine.Option(
        order = 2,
        names = ["--device-locale"],
        description = ["a combination of lowercase ISO-639-1 code and uppercase ISO-3166-1 code i.e. \"de_DE\" for Germany"],
    )
    var deviceLocale: String? = null

    @CommandLine.Option(
        order = 3,
        names = ["--device-model"],
        description = [
            "Device model to run against",
            "  iOS: iPhone-11, iPhone-17-Pro, etc. Run command: maestro list-devices",
            "  Android: pixel_6, pixel_7, etc. Run command: maestro list-devices"
        ],
    )
    var deviceModel: String? = null

    @CommandLine.Option(
        order = 4,
        names = ["--device-os"],
        description = [
            "OS version to use, or a full Android system image:",
            "  iOS: iOS-18-2, iOS-26-2 etc. maestro list-devices",
            "  Android: android-33, android-34, etc. maestro list-devices",
            "  Android (full image): system-images;android-34;google_apis_playstore;arm64-v8a",
        ],
    )
    var deviceOs: String? = null

    @CommandLine.Option(
        order = 6,
        names = ["--force-create"],
        description = ["Will override existing device if it already exists"],
    )
    var forceCreate: Boolean = false

    override fun call(): Int {
        if (EnvUtils.isWSL()) {
            throw CliError("This command is not supported in Windows WSL. You can launch your emulator manually.")
        }
        // What is no platform takes no engine to say.
        TestDevices.known(platform)

        // The engine keeps its log where a run of flows keeps its files, as this command always has.
        val logs = TestOutput(debugOutput = null, flatten = false).logs
        EngineApi(engine, logs, parent?.verbose == true).use { api ->
            DeviceStarter.start(api, options = options())
        }
        return 0
    }

    /** What the user asked for, by the names the Maestro 2 engine has for it. */
    private fun options(): JsonObject = buildJsonObject {
        put("platform", platform)
        deviceModel?.let { put("device_model", it) }
        deviceOs?.let { put("device_os", it) }
        osVersion?.let { put("os_version", it) }
        deviceLocale?.let { put("device_locale", it) }
        if (forceCreate) put("force_create", true)
        parent?.host?.let { put("host", it) }
        parent?.port?.let { put("port", it) }
        parent?.driverHostPort?.let { put("driver_host_port", it) }
    }
}
