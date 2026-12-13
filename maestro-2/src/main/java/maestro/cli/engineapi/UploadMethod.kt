package maestro.cli.engineapi

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import maestro.cli.util.FileUtils.isWebFlow
import maestro.cli.util.FileUtils.isZip
import maestro.cli.util.zipApp
import maestro.cli.web.WebInteractor
import maestro.device.CPU_ARCHITECTURE
import maestro.device.DeviceSpec
import maestro.device.Platform
import maestro.device.locale.AndroidLocale
import maestro.device.serialization.DeviceSpecModule
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withInjectedShellEnvVars
import maestro.orchestra.validation.AppMetadataAnalyzer
import maestro.orchestra.validation.AppValidationException
import maestro.orchestra.validation.AppValidator
import maestro.orchestra.validation.WorkspaceValidationException
import maestro.orchestra.validation.WorkspaceValidator
import maestro.orchestra.workspace.WorkspaceExecutionPlanner
import maestro.orchestra.workspace.WorkspaceUtils
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.io.path.absolute

/**
 * `prepare_upload`: what the client asks of an engine to send flows to Maestro Cloud.
 *
 * The client talks to the cloud: it signs in, uploads, and follows the run. What makes flows runnable, which
 * files they need and what an app file holds are the engine's to know. So the client hands over what the user
 * gave it, once, and gets back what to send, or the reason that nothing can be sent. Paths are absolute, as
 * the two processes need not share a directory.
 */
internal object UploadMethod {

    /**
     * Checks that the flows at `flows` can be run and are for the app, and writes what an upload sends into
     * `dir`, which is the client's to make and to remove. `include_tags` and `exclude_tags` choose among the
     * flows, and `config` stands in for the workspace's own. The app is `app_file`, or one the cloud has
     * already, `app_binary_id`, which is the cloud's to check.
     *
     * Returns
     * - `workspace`: the flows and the files they use, as one archive.
     * - `app`: the app as the cloud takes it. There is none when the cloud has it already, or none was given.
     * - `web`: whether the flows are for a browser, and so need no app. Flows that are not, given with no
     *   app, are checked no further: that an app is missing is the client's to say.
     * - `env`: what the flows run with, which is `env` and what the engine adds to it.
     * - `device_spec`: the device to ask the cloud for, in place of `device_model`, `device_os` and
     *   `device_locale`, when `device_os` names a whole Android system image.
     *
     * What is wrong with the flows or the app fails the request, with a message that is the user's to read.
     */
    fun prepare(params: JsonObject): JsonObject {
        val flows = params.file("flows")
        val dir = params.file("dir").toPath()
        val config = params.optionalFile("config")
        val appFile = params.optionalFile("app_file")
        val appBinaryId = params.string("app_binary_id")
        val includeTags = params.strings("include_tags")
        val excludeTags = params.strings("exclude_tags")

        try {
            WorkspaceExecutionPlanner.plan(
                input = setOf(flows.toPath().toAbsolutePath()),
                includeTags = includeTags,
                excludeTags = excludeTags,
                config = config?.toPath()?.toAbsolutePath(),
            )
        } catch (e: Exception) {
            throw EngineApiError("Upload aborted. Received error when evaluating flow(s):\n\n${e.message}")
        }
        val env = params.stringMap("env").withInjectedShellEnvVars().withDefaultEnvVars(flows)
        val web = flows.isWebFlow()

        val workspace = dir.resolve("workspace.zip")
        WorkspaceUtils.createWorkspaceZip(
            file = flows.toPath().absolute(),
            out = workspace,
            configOverride = config?.toPath()?.absolute(),
        )
        val app = when {
            appBinaryId != null -> null
            appFile != null -> if (appFile.isZip()) appFile else zipApp(appFile.absoluteFile, dir)
            // Where a browser's flows start stands in for an app.
            web -> WebInteractor.createManifestFromWorkspace(flows)?.let { manifest ->
                Files.move(manifest.toPath(), dir.resolve("manifest.json"), StandardCopyOption.REPLACE_EXISTING).toFile()
            }
            else -> null
        }

        fun answer(deviceSpec: DeviceSpec? = null) = buildJsonObject {
            put("workspace", workspace.toString())
            app?.let { put("app", it.path) }
            put("web", web)
            putJsonObject("env") { env.forEach { (name, value) -> put(name, value) } }
            deviceSpec?.let { put("device_spec", Json.parseToJsonElement(DEVICE_SPEC_JSON.writeValueAsString(it))) }
        }
        // Flows for an app, and no app: there is nothing to check them against, nor to run them on.
        if (appFile == null && appBinaryId == null && !web) return answer()

        var platform: Platform? = null
        if (appBinaryId == null) {
            val appValidator = AppValidator(
                appFileValidator = { AppMetadataAnalyzer.validateAppFile(it) },
                webManifestProvider = if (web) {
                    { WebInteractor.createManifestFromWorkspace(flows) }
                } else null,
            )
            val found = try {
                appValidator.validate(appFile = app, appBinaryId = null)
            } catch (e: AppValidationException) {
                throw EngineApiError(e.message ?: "App validation failed")
            }
            platform = found.platform

            // Against the app's id, so that flows for another app are caught before they are uploaded.
            try {
                WorkspaceValidator().validate(
                    workspace = workspace.toFile(),
                    appId = found.appIdentifier,
                    env = env,
                    includeTags = includeTags,
                    excludeTags = excludeTags,
                )
            } catch (e: WorkspaceValidationException) {
                throw EngineApiError(e.message ?: "Workspace validation failed")
            }
        }

        // The shape of device_os is the only switch: a full 'system-images;<os>;<tag>;<abi>' path builds a typed
        // DeviceSpec.Android, which is sent instead of the loose fields; a version, or none, keeps the loose fields.
        val image = params.string("device_os")?.takeIf { it.startsWith("system-images;") }
        val deviceSpec = image?.let {
            // A full system-image path is Android by construction. An app that was looked at here and is not
            // Android fails now, rather than being sent with an Android spec. The cloud guards too.
            if (appBinaryId == null && platform != Platform.ANDROID) {
                throw EngineApiError(
                    "--device-os is a full Android system image ($image) but the app is ${platform?.description}."
                )
            }
            val segments = image.split(";")
            DeviceSpec.Android(
                model = params.string("device_model") ?: DeviceSpec.Android.DEFAULT.model,
                os = segments[1],
                systemImageOverride = image,
                locale = params.string("device_locale")?.let { AndroidLocale.fromString(it) }
                    ?: DeviceSpec.Android.DEFAULT.locale,
                cpuArchitecture = CPU_ARCHITECTURE.entries.firstOrNull { it.value == segments[3] }
                    ?: CPU_ARCHITECTURE.ARM64,
            )
        }

        return answer(deviceSpec)
    }

    // Without the module, DeviceSpec.Android's systemImageOverride (@get:JsonIgnore, see DeviceSpec.kt) is
    // invisible to Jackson's bean introspection, and the spec would go out without the system image.
    private val DEVICE_SPEC_JSON = jacksonObjectMapper().registerModule(DeviceSpecModule())
}
