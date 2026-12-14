package maestro.cli.runner

import kotlinx.serialization.json.JsonObject
import maestro.cli.CliError
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.EngineDevice
import maestro.cli.engine.FlowEnv
import maestro.cli.engine.FlowPlan
import maestro.cli.engine.FlowRun
import maestro.cli.runner.resultview.FlowProgress
import maestro.cli.runner.resultview.ResultView
import maestro.cli.runner.resultview.UiState
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import kotlin.concurrent.thread
import kotlin.io.path.absolute
import kotlin.io.path.isDirectory

/**
 * Runs one flow again each time one of its files changes, and each time the user presses ENTER: what
 * `maestro test --continuous` does. It goes on until the user ends it.
 *
 * The engine API has no way to stop a run. A run that is still going when the flow is to run again is ended
 * with its engine, and the next run starts another engine, which connects to the device anew.
 */
internal class ContinuousFlow(
    private val device: EngineDevice,
    /** What the user gave the flow. */
    private val env: Map<String, String>,
    /** The engine's own options: what the user asked of it, and what its plan asked to be handed back. */
    private val options: JsonObject,
    /** Starts an engine. Ending the engines it started, when this process ends, is the caller's to do. */
    private val newEngine: () -> EngineApi,
    /** Whether this process is on its way out, when a run that ends badly is no news. */
    private val leaving: () -> Boolean,
    /** Makes what shows the flow, once there is something to show. */
    newView: () -> ResultView,
) {
    private val view by lazy(newView)
    private val watcher = FileWatcher()

    private class Attempt {
        /** Set once the run is no longer wanted. Nothing it does after that is shown. */
        var abandoned = false

        /** Fails when the engine could not run a flow at all, such as on a device it cannot connect to. */
        val failure = CompletableFuture<Nothing>()
        lateinit var thread: Thread
    }

    /** Runs [flow], on [engine] to begin with. Throws [CliError] when an engine cannot run a flow at all. */
    fun run(flow: File, engine: EngineApi): Nothing {
        var current = engine
        var attempt: Attempt? = null
        // What the files of the flow held when it last started.
        var ran: String? = null
        while (true) {
            val files = filesOf(flow, current)
            val held = contents(files)
            if (held != ran) {
                attempt?.takeIf { it.thread.isAlive }?.let { ongoing ->
                    show(ongoing, UiState.Error("Interrupted"), last = true)
                    current.close()
                    ongoing.thread.join()
                    current = newEngine()
                }
                ran = held
                attempt = start(flow, current)
            }
            if (CliWatcher.waitForFileChangeOrEnter(watcher, files, attempt?.failure) == CliWatcher.SignalType.ENTER) {
                // ENTER has the flow run again, changed or not.
                ran = null
            }
        }
    }

    private fun start(flow: File, engine: EngineApi) = Attempt().also { attempt ->
        attempt.thread = thread(name = "flow", isDaemon = true) {
            var progress: FlowProgress? = null
            try {
                val run = FlowRun.run(
                    engine,
                    FlowRun.Request(
                        device = device.id,
                        flow = flow,
                        env = FlowEnv.forShard(FlowEnv.withShell(env), shardIndex = null),
                        options = options,
                    ),
                    object : FlowRun.Listener {
                        override fun onFlow(flow: FlowRun.Flow) {
                            val listed = FlowProgress(flow, device.name)
                            progress = listed
                            show(attempt, UiState.Running(listed))
                        }

                        override fun onCommand(update: FlowRun.CommandUpdate) {
                            val listed = progress ?: return
                            if (listed.update(update)) show(attempt, UiState.Running(listed))
                        }
                    },
                )
                // A command that failed shows as failed. A flow that stopped for another reason, or could not
                // be read, says why in the place of its commands.
                val error = run.error
                if (!run.passed && error != null && error.command == null) show(attempt, UiState.Error(error.detail ?: error.message))
            } catch (e: Throwable) {
                // The engine going away is how a run is stopped, and how this process ends.
                val stopped = synchronized(this) { attempt.abandoned } || leaving()
                if (!stopped) attempt.failure.completeExceptionally(if (e is EngineApiException) CliError(e.message.orEmpty()) else e)
            }
        }
    }

    /** Shows [state] for [attempt], unless the run is no longer wanted. The [last] thing shown for a run abandons it. */
    @Synchronized
    private fun show(attempt: Attempt, state: UiState, last: Boolean = false) {
        if (attempt.abandoned) return
        attempt.abandoned = last
        view.setState(state)
    }

    /**
     * The files the flow is made of, as the engine knows them: the flow, and what it runs and reads. A flow
     * that cannot be read is watched alone, until it can.
     */
    private fun filesOf(flow: File, engine: EngineApi): List<Path> {
        val needed = try {
            FlowPlan.ask(engine, FlowPlan.Request(flows = listOf(flow), workspace = true)).workspace?.files.orEmpty()
        } catch (e: EngineApiException) {
            emptyList()
        }
        return (listOf(flow.toPath()) + needed).map { it.absolute() }.distinct().filter { it.parent?.isDirectory() ?: false }
    }

    private fun contents(files: List<Path>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        files.forEach { file ->
            digest.update(file.toString().toByteArray())
            digest.update(runCatching { Files.readAllBytes(file) }.getOrDefault(ByteArray(0)))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
