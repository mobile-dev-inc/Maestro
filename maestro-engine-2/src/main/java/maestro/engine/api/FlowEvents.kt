package maestro.engine.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import maestro.engine.runner.CommandListener
import maestro.orchestra.CompositeCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.Orchestra
import maestro.orchestra.debug.CommandStatus
import maestro.orchestra.yaml.YamlCommandReader
import maestro.utils.Insight
import java.util.IdentityHashMap

/**
 * Tells the client what a run is doing, in two events.
 *
 * `flow` comes once, before anything runs: the name of the flow and its commands, as a tree. A command has an
 * `id`, the `text` that describes it and, where it was written in a file, its `yaml`. One that is not for
 * showing, such as the configuration a flow starts with, is `hidden`. A command that runs others has them as
 * its `commands`, also when there are none, and what a flow runs before and after its commands is in
 * `on_start` and `on_complete`, for the flow itself and for each flow it runs.
 *
 * `command` comes each time something about a command changes, with its `id` and what is new: its `status`
 * (`pending`, `running`, `completed`, `failed`, `warned` or `skipped`), with the `error` that failed it and
 * the `duration_ms` it ran for; its `text` once its scripts are evaluated; how many `runs` it has had; the
 * `logs` it wrote; an `insight` about it, which has the level `none` once it no longer holds.
 *
 * A command that `flow` did not list is one this engine runs besides those of the file: the variables it
 * defines before anything else. The first event about it says its `text`, and that it is `hidden`.
 */
internal class FlowEvents(private val emit: EngineApiEmit) : CommandListener {

    private val ids = IdentityHashMap<MaestroCommand, String>()
    private val startedAt = HashMap<String, Long>()

    /** The commands an insight was told of, which is told again once it is gone. */
    private val withInsight = HashSet<String>()

    /** The command the flow failed at: the first to fail, which is the innermost where commands run others. */
    @Volatile
    var failedAt: String? = null
        private set

    /** Says which flow this is. [commands] are the ones the flow file holds, and nothing that was added to run them. */
    fun flow(name: String, commands: List<MaestroCommand>) {
        val config = YamlCommandReader.getConfig(commands)
        emit("flow", buildJsonObject {
            put("name", name)
            putCommands("on_start", config?.onFlowStart?.commands)
            putCommands("commands", commands)
            putCommands("on_complete", config?.onFlowComplete?.commands)
        })
    }

    @Synchronized
    override fun onStatus(command: MaestroCommand, status: CommandStatus, error: Throwable?) {
        val listed = ids[command]
        val id = listed ?: (ids.size + 1).toString().also { ids[command] = it }
        val now = System.currentTimeMillis()
        if (status == CommandStatus.FAILED && failedAt == null) failedAt = id
        emit("command", buildJsonObject {
            put("id", id)
            if (listed == null) {
                put("text", command.description())
                if (command.asCommand()?.visible() == false) put("hidden", true)
            }
            put("status", status.name.lowercase())
            when (status) {
                CommandStatus.RUNNING -> startedAt[id] = now
                CommandStatus.PENDING -> startedAt.remove(id)
                else -> startedAt.remove(id)?.let { put("duration_ms", now - it) }
            }
            error?.let { put("error", it.message ?: it.toString()) }
        })
    }

    @Synchronized
    override fun onMetadata(command: MaestroCommand, metadata: Orchestra.CommandMetadata) {
        val id = ids[command] ?: return
        emit("command", buildJsonObject {
            put("id", id)
            metadata.evaluatedCommand?.let { put("text", it.description()) }
            metadata.numberOfRuns?.let { put("runs", it) }
            if (metadata.logMessages.isNotEmpty()) putJsonArray("logs") { metadata.logMessages.forEach { add(it) } }
            val insight = metadata.insight
            // One that no longer holds is told of once more, where it was told of while it did.
            val holds = insight.level != Insight.Level.NONE
            val wasTold = if (holds) !withInsight.add(id) else withInsight.remove(id)
            if (holds || wasTold) {
                putJsonObject("insight") {
                    put("level", insight.level.name.lowercase())
                    put("message", insight.message)
                }
            }
        })
    }

    private fun JsonObjectBuilder.putCommands(key: String, commands: List<MaestroCommand>?) {
        if (commands == null) return
        putJsonArray(key) { commands.forEach { add(describe(it)) } }
    }

    private fun describe(command: MaestroCommand): JsonObject = buildJsonObject {
        // In the order the commands are written, which is the order they are listed in.
        put("id", ids.getOrPut(command) { (ids.size + 1).toString() })
        put("text", command.description())
        command.sourceInfo?.let { put("yaml", it.source.substring(it.startOffset, it.endOffset)) }
        if (command.asCommand()?.visible() == false) put("hidden", true)

        val composite = command.asCommand() as? CompositeCommand
        putCommands("on_start", composite?.config()?.onFlowStart?.commands)
        putCommands("commands", composite?.subCommands())
        putCommands("on_complete", composite?.config()?.onFlowComplete?.commands)
    }
}
