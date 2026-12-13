package maestro.cli.engineapi

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withInjectedShellEnvVars
import maestro.orchestra.validation.WorkspaceValidationException
import maestro.orchestra.validation.WorkspaceValidator
import maestro.orchestra.workspace.WorkspaceExecutionPlanner
import maestro.orchestra.workspace.WorkspaceUtils
import maestro.orchestra.yaml.YamlCommandReader
import maestro.utils.TempFileHandler
import java.io.File
import java.nio.file.Path

/**
 * The `plan` method: which flows a selection holds and in what order they run, without running them.
 *
 * It is what the client goes by to run flows one at a time, and to send them to run somewhere else. What
 * makes a file a flow, which flows the tags and the workspace's configuration leave, and what a flow needs
 * beside itself are this engine's to know. Paths are absolute, as the two processes need not share a
 * directory.
 */
internal object PlanMethod {

    /**
     * `flows` are the paths the user gave: flow files, or folders of them. `include_tags` and `exclude_tags`
     * choose among the flows, and `config` stands in for the workspace's own configuration.
     *
     * Returns `groups`, to be run in the order given. A group holds `flows`, `ordered`, whether they have
     * to run one after another in the order given, as the flows the workspace orders do, and
     * `stop_on_failure`: whether a flow that fails ends the group. A flow has its `path`, the `name` it
     * goes by, the `tags` and `properties` it declares and, when it runs in a browser and not on an app, the
     * `url` it starts at.
     *
     * What the workspace's configuration asks of a run comes with them: `output_dir`, where it wants the
     * files of its runs, and `options`, which are to be handed back with each `run` of these flows (see
     * [DeviceSessions]).
     *
     * `workspace: true` asks for what it takes to run the flows somewhere else, as `workspace`:
     * - `root` and `files`: every file to take along, each to be kept at its place under `root`.
     * - `config`: the text of the workspace configuration that selects the same flows there, to go along as
     *   `config.yaml` in `root`. There is none when there is nothing to configure.
     * - `env`: what the flows are to be given there, which is `env` and what this engine adds to it.
     *
     * `app_id` asks that the flows be checked against the app they are to run on, as they will be where they
     * are sent. Both take a selection that is one path.
     *
     * What is wrong with the flows fails the request, with a message that is the user's to read.
     */
    fun plan(params: JsonObject): JsonObject {
        val flows = params.strings("flows").map { File(it) }
        if (flows.isEmpty()) throw EngineApiError("flows is required")
        val config = params.optionalFile("config")
        val includeTags = params.strings("include_tags")
        val excludeTags = params.strings("exclude_tags")
        val appId = params.string("app_id")
        val wantsWorkspace = (params["workspace"] as? JsonPrimitive)?.booleanOrNull == true

        val plan = try {
            WorkspaceExecutionPlanner.plan(
                input = flows.map { it.toPath().toAbsolutePath() }.toSet(),
                includeTags = includeTags,
                excludeTags = excludeTags,
                config = config?.toPath()?.toAbsolutePath(),
            )
        } catch (e: Exception) {
            throw EngineApiError(e.message ?: e.toString())
        }

        val elsewhere = if (wantsWorkspace || appId != null) {
            val only = flows.singleOrNull()
                ?: throw EngineApiError("Flows that are to run somewhere else are given as one file or one folder")
            Elsewhere(only, config, params.stringMap("env").withInjectedShellEnvVars().withDefaultEnvVars(only))
        } else {
            null
        }
        if (elsewhere != null && appId != null) elsewhere.check(appId, includeTags, excludeTags)

        return buildJsonObject {
            putJsonArray("groups") {
                fun group(paths: List<Path>, ordered: Boolean, stopOnFailure: Boolean) {
                    if (paths.isEmpty()) return
                    addJsonObject {
                        put("ordered", ordered)
                        put("stop_on_failure", stopOnFailure)
                        putJsonArray("flows") {
                            paths.forEach { path ->
                                // The planner has read each flow's configuration already. Should one not read
                                // now, the flow still runs, and says then what is wrong with it.
                                val config = runCatching { YamlCommandReader.readConfig(path) }.getOrNull()
                                addJsonObject {
                                    put("path", path.toString())
                                    put("name", config?.name ?: path.toFile().nameWithoutExtension)
                                    config?.url?.let { put("url", it) }
                                    config?.tags?.takeIf { it.isNotEmpty() }?.let { tags ->
                                        putJsonArray("tags") { tags.forEach { add(JsonPrimitive(it)) } }
                                    }
                                    config?.properties?.takeIf { it.isNotEmpty() }?.let { properties ->
                                        putJsonObject("properties") { properties.forEach { (name, value) -> put(name, value) } }
                                    }
                                }
                            }
                        }
                    }
                }
                // The flows the workspace orders come first, and end at a failure unless it says to go on.
                group(plan.sequence.flows, ordered = true, stopOnFailure = plan.sequence.continueOnFailure != true)
                group(plan.flowsToRun, ordered = false, stopOnFailure = false)
            }
            plan.workspaceConfig.testOutputDir?.let { put("output_dir", it) }
            plan.workspaceConfig.platform?.ios?.snapshotKeyHonorModalViews?.let { honor ->
                putJsonObject("options") { put("ios_snapshot_key_honor_modal_views", honor) }
            }
            if (elsewhere != null && wantsWorkspace) put("workspace", elsewhere.workspace())
        }
    }

    /** The flows at [flows], as they go to run somewhere else. */
    private class Elsewhere(val flows: File, val config: File?, val env: Map<String, String>) {

        fun workspace(): JsonObject {
            val contents = WorkspaceUtils.workspaceContents(
                file = flows.toPath().toAbsolutePath(),
                configOverride = config?.toPath()?.toAbsolutePath(),
            )
            return buildJsonObject {
                put("root", contents.root.toString())
                putJsonArray("files") { contents.files.forEach { add(JsonPrimitive(it.toString())) } }
                contents.config?.let { put("config", it) }
                putJsonObject("env") { env.forEach { (name, value) -> put(name, value) } }
            }
        }

        /**
         * Against the app's id, so that flows for another app are caught before they are sent. The check is
         * the one made where they arrive, which is given them as one archive.
         */
        fun check(appId: String, includeTags: List<String>, excludeTags: List<String>) {
            TempFileHandler().use { temp ->
                val archive = temp.createTempDirectory().toPath().resolve("workspace.zip")
                WorkspaceUtils.createWorkspaceZip(
                    file = flows.toPath().toAbsolutePath(),
                    out = archive,
                    configOverride = config?.toPath()?.toAbsolutePath(),
                )
                try {
                    WorkspaceValidator().validate(
                        workspace = archive.toFile(),
                        appId = appId,
                        env = env,
                        includeTags = includeTags,
                        excludeTags = excludeTags,
                    )
                } catch (e: WorkspaceValidationException) {
                    throw EngineApiError(e.message ?: "Workspace validation failed")
                }
            }
        }
    }
}
