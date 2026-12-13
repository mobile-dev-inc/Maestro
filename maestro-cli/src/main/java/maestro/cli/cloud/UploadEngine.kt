package maestro.cli.cloud

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.cli.CliError
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths

/**
 * What an upload to Maestro Cloud asks of the engine that runs the flows.
 *
 * The cloud is the client's to talk to. What makes flows runnable, which files they need and what an app
 * file holds are the engine's to know. So the engine is handed what the user gave, once, and hands back what
 * to send.
 */
internal fun interface UploadEngine {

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
     * are [forBrowser]. For any other flows, given with no app, the engine has checked nothing but that they
     * can be run.
     *
     * [deviceSpec] is the device to ask the cloud for when the device OS that was asked for is a whole Android
     * system image, and null when the cloud is to be sent the model, OS and locale as they were given. What it
     * holds is between the engine and the cloud.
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
     * Throws [CliError], with the engine's own words, when the engine finds something wrong.
     */
    fun prepare(request: Request, dir: Path): Prepared
}

/** The engine's part of an upload, asked for over its API. See `UploadMethod` in `maestro-2`. */
internal class EngineApiUploads(private val api: EngineApi) : UploadEngine {

    override fun prepare(request: UploadEngine.Request, dir: Path): UploadEngine.Prepared {
        val params = buildJsonObject {
            put("flows", request.flows.absolutePath)
            put("dir", dir.toAbsolutePath().toString())
            request.config?.let { put("config", it.absolutePath) }
            request.appFile?.let { put("app_file", it.absolutePath) }
            request.appBinaryId?.let { put("app_binary_id", it) }
            putJsonArray("include_tags") { request.includeTags.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("exclude_tags") { request.excludeTags.forEach { add(JsonPrimitive(it)) } }
            putJsonObject("env") { request.env.forEach { (name, value) -> put(name, value) } }
            request.deviceModel?.let { put("device_model", it) }
            request.deviceOs?.let { put("device_os", it) }
            request.deviceLocale?.let { put("device_locale", it) }
        }
        val result = try {
            api.call("prepare_upload", params)
        } catch (e: EngineApiException) {
            throw CliError(e.message.orEmpty())
        }
        return UploadEngine.Prepared(
            workspace = Paths.get(result.getValue("workspace").jsonPrimitive.content),
            app = (result["app"] as? JsonPrimitive)?.let { File(it.content) },
            forBrowser = result.getValue("web").jsonPrimitive.boolean,
            env = result.getValue("env").jsonObject.mapValues { it.value.jsonPrimitive.content },
            // As the engine wrote it.
            deviceSpec = (result["device_spec"] as? JsonObject)?.let { JSON.readTree(it.toString()) },
        )
    }

    private companion object {
        val JSON = jacksonObjectMapper()
    }
}
