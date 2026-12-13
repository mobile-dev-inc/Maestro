package maestro.cli.cloud

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import maestro.cli.CliError
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.FlowPlan
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** Makes what the user gave for an upload into what Maestro Cloud is sent. */
internal fun interface UploadPreparer {

    /** What the user gave for an upload. The app is [appFile], or one the cloud has already, [appBinaryId]. */
    class Request(
        val flows: File,
        val config: File? = null,
        val appFile: File? = null,
        val appBinaryId: String? = null,
        val includeTags: List<String> = emptyList(),
        val excludeTags: List<String> = emptyList(),
        val env: Map<String, String> = emptyMap(),
        val deviceModel: String? = null,
        val deviceOs: String? = null,
        val deviceLocale: String? = null,
    )

    /**
     * What an upload sends: the flows and the files they use, [workspace], the [app], and what the flows run
     * with, [env].
     *
     * There is no [app] when the cloud has it already, or when none was given. None is needed for flows that
     * are [forBrowser]. For any other flows, given with no app, nothing has been checked but that they can be
     * run.
     *
     * [deviceSpec] is the device to ask the cloud for when the device OS that was asked for is a whole Android
     * system image, and null when the cloud is to be sent the model, OS and locale as they were given.
     */
    class Prepared(
        val workspace: Path,
        val app: File?,
        val forBrowser: Boolean,
        val env: Map<String, String>,
        val deviceSpec: JsonNode?,
    )

    /**
     * Checks that the flows can be run and are for the app, and writes the archives to send into [dir].
     * Throws [CliError] for what is wrong with the flows or the app.
     */
    fun prepare(request: Request, dir: Path): Prepared
}

/**
 * Prepares an upload with what an engine says of the flows.
 *
 * The cloud is the client's to talk to, and so is what the cloud takes: the archives, which apps it can run,
 * how a device is described to it. What makes flows runnable, which files they need and whether they are for
 * an app are the engine's to know, and are asked of it: see [FlowPlan].
 */
internal class EngineUploads(private val ask: (FlowPlan.Request) -> FlowPlan) : UploadPreparer {

    constructor(engine: EngineApi) : this({ request -> FlowPlan.ask(engine, request) })

    override fun prepare(request: UploadPreparer.Request, dir: Path): UploadPreparer.Prepared {
        fun plan(appId: String? = null) = ask(
            FlowPlan.Request(
                flows = listOf(request.flows),
                config = request.config,
                includeTags = request.includeTags,
                excludeTags = request.excludeTags,
                env = request.env,
                workspace = true,
                appId = appId,
            ),
        )

        val plan = try {
            plan()
        } catch (e: EngineApiException) {
            throw CliError("Upload aborted. Received error when evaluating flow(s):\n\n${e.message}")
        }
        val flows = plan.workspace ?: throw CliError("The Maestro engine did not say which files the flows need")
        // Where a browser's flows start stands in for an app.
        val start = plan.flows.firstNotNullOfOrNull { it.url }
        val forBrowser = start != null

        val workspace = dir.resolve("workspace.zip")
        WorkspaceArchive.write(flows, workspace)
        val app = when {
            request.appBinaryId != null -> null
            request.appFile != null -> AppFile.archived(request.appFile, dir)
            start != null -> dir.resolve("manifest.json").also { Files.writeString(it, "{\n    \"url\": \"$start\"\n}") }.toFile()
            else -> null
        }

        fun prepared(deviceSpec: JsonNode? = null) = UploadPreparer.Prepared(workspace, app, forBrowser, flows.env, deviceSpec)
        // Flows for an app, and no app: there is nothing to check them against, nor to run them on.
        if (app == null && request.appBinaryId == null) return prepared()

        var platform: Platform? = null
        if (app != null) {
            val found = AppFile.read(app)
                ?: throw CliError("Could not determine platform. Provide a valid --app-file or --app-binary-id.")
            platform = found.platform
            // Against the app's id, so that flows for another app are caught before they are uploaded.
            try {
                plan(appId = found.id)
            } catch (e: EngineApiException) {
                throw CliError(e.message.orEmpty())
            }
        }

        return prepared(androidSystemImage(request, platform))
    }

    /**
     * The device to ask the cloud for when `--device-os` is a whole 'system-images;<os>;<tag>;<abi>' path,
     * which is sent in place of the loose model, OS and locale. A version, or none, keeps the loose fields.
     *
     * It is written as the cloud reads a device: what is the cloud's default is left out.
     */
    private fun androidSystemImage(request: UploadPreparer.Request, platform: Platform?): JsonNode? {
        val image = request.deviceOs?.takeIf { it.startsWith("system-images;") } ?: return null
        // A full system-image path is Android by construction. An app that was looked at here and is not
        // Android fails now, rather than being sent with an Android device. The cloud guards too.
        if (request.appBinaryId == null && platform != Platform.ANDROID) {
            throw CliError("--device-os is a full Android system image ($image) but the app is ${platform?.description}.")
        }
        val segments = image.split(";")
        if (segments.size != 4) throw CliError("systemImage must be a full 'system-images;<os>;<tag>;<abi>' string")
        val model = request.deviceModel ?: DEFAULT_ANDROID_MODEL
        val os = segments[1]
        if (model.isBlank()) throw CliError("DeviceSpec.Android: model cannot be blank")
        if (os.isBlank()) throw CliError("DeviceSpec.Android: os cannot be blank")
        val architecture = ARCHITECTURES[segments[3]]
            ?: throw CliError("systemImage abi segment (${segments[3]}) must match cpuArchitecture (arm64-v8a)")
        val locale = request.deviceLocale?.let { asked ->
            val parts = asked.split("_", "-")
            if (parts.size != 2) {
                throw CliError("Failed to validate device locale, $asked is not a valid format. Expected format: language_country, e.g., en_US.")
            }
            "${parts[0]}_${parts[1]}"
        }

        return JSON.createObjectNode().apply {
            put("platform", "ANDROID")
            put("model", model)
            put("os", os)
            put("systemImage", image)
            if (locale != null && locale != DEFAULT_LOCALE) {
                putObject("locale").put("code", locale).put("platform", "ANDROID")
            }
            if (architecture != DEFAULT_ARCHITECTURE) put("cpuArchitecture", architecture)
        }
    }

    private companion object {
        val JSON = jacksonObjectMapper()

        const val DEFAULT_ANDROID_MODEL = "pixel_6"
        const val DEFAULT_LOCALE = "en_US"
        const val DEFAULT_ARCHITECTURE = "ARM64"

        /** The last part of a system image path, and what the cloud calls that architecture. */
        val ARCHITECTURES = mapOf("x86_64" to "X86_64", "arm64-v8a" to DEFAULT_ARCHITECTURE, "unknown" to "UNKNOWN")
    }
}
