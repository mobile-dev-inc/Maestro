package maestro.cli.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.nio.file.Path
import java.nio.file.Paths

/**
 * What an engine says about a selection of flows without running them: which flows it holds, and in what
 * order they run. It is the `plan` of the engine API: see `README.md`, beside this file.
 *
 * The [groups] run in the order given.
 */
internal class FlowPlan(
    val groups: List<Group>,
    val workspace: Workspace?,
    /** Where the workspace's configuration wants the files of its runs, as it is written there. */
    val outputDir: String? = null,
    /** What the engine asks to be handed back, as it is, with each run of these flows. */
    val options: JsonObject = JsonObject(emptyMap()),
) {

    /**
     * Flows that run together. When [ordered], they have to run one after another in the order given, and so
     * on one device. Flows that are not may be spread over devices. One that fails ends the group when
     * [stopOnFailure].
     */
    class Group(val stopOnFailure: Boolean, val flows: List<Flow>, val ordered: Boolean = false)

    /**
     * A flow file, the [name] it goes by, and the [tags] and [properties] it declares. A flow that runs in a
     * browser, and not on an app, has the [url] it starts at.
     */
    class Flow(
        val path: Path,
        val url: String?,
        val name: String = path.toFile().nameWithoutExtension,
        val tags: List<String> = emptyList(),
        val properties: Map<String, String> = emptyMap(),
    )

    /**
     * What it takes to run the flows somewhere else: the [files], each to be kept at its place under [root],
     * the text of the workspace configuration that selects the same flows there, [config], and what the flows
     * are to be given, [env].
     */
    class Workspace(val root: Path, val files: List<Path>, val config: String?, val env: Map<String, String>)

    val flows: List<Flow> get() = groups.flatMap { it.flows }

    /**
     * The flows the user gave, as files or folders, [flows], narrowed by the tags, with [config] in place of
     * the workspace's own configuration. [workspace] asks for [FlowPlan.workspace], and [appId] to have the
     * flows checked against the app they are to run on.
     */
    class Request(
        val flows: List<File>,
        val config: File? = null,
        val includeTags: List<String> = emptyList(),
        val excludeTags: List<String> = emptyList(),
        val env: Map<String, String> = emptyMap(),
        val workspace: Boolean = false,
        val appId: String? = null,
    )

    companion object {

        /** Throws [EngineApiException], with the engine's words for what is wrong with the flows. */
        fun ask(engine: EngineApi, request: Request): FlowPlan {
            val result = engine.call("plan", buildJsonObject {
                putJsonArray("flows") { request.flows.forEach { add(JsonPrimitive(it.absolutePath)) } }
                request.config?.let { put("config", it.absolutePath) }
                putJsonArray("include_tags") { request.includeTags.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("exclude_tags") { request.excludeTags.forEach { add(JsonPrimitive(it)) } }
                putJsonObject("env") { request.env.forEach { (name, value) -> put(name, value) } }
                if (request.workspace) put("workspace", true)
                request.appId?.let { put("app_id", it) }
            })
            return FlowPlan(
                groups = result.objects("groups").map { group ->
                    Group(
                        ordered = (group["ordered"] as? JsonPrimitive)?.booleanOrNull == true,
                        stopOnFailure = (group["stop_on_failure"] as? JsonPrimitive)?.booleanOrNull == true,
                        flows = group.objects("flows").map { flow ->
                            val path = Paths.get(flow.text("path") ?: throw malformed())
                            Flow(
                                path = path,
                                url = flow.text("url"),
                                name = flow.text("name") ?: path.toFile().nameWithoutExtension,
                                tags = (flow["tags"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                                properties = flow.texts("properties"),
                            )
                        },
                    )
                },
                workspace = (result["workspace"] as? JsonObject)?.let { workspace ->
                    Workspace(
                        root = Paths.get(workspace.text("root") ?: throw malformed()),
                        files = (workspace["files"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                            .map { Paths.get(it) },
                        config = workspace.text("config"),
                        env = workspace.texts("env"),
                    )
                },
                outputDir = result.text("output_dir"),
                options = result["options"] as? JsonObject ?: JsonObject(emptyMap()),
            )
        }

        private fun JsonObject.texts(key: String): Map<String, String> =
            (this[key] as? JsonObject).orEmpty()
                .mapNotNull { (name, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { name to it } }
                .toMap()

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.objects(key: String): List<JsonObject> =
            (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

        private fun malformed() = EngineApiException("The Maestro engine answered plan with something that is not a plan")
    }
}
