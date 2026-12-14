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
import maestro.cli.util.PrintUtils
import java.nio.file.Path

/**
 * Runs one flow on one device and shows its commands as they run: what `maestro test` does with one flow
 * that no report is wanted of.
 */
internal class TestFlow(
    private val engine: EngineApi,
    private val device: EngineDevice,
    /** What the user gave the flow. */
    private val env: Map<String, String>,
    /** The engine's own options: what the user asked of it, and what its plan asked to be handed back. */
    private val options: JsonObject,
    /** Where the files of the run go. The flow gets a folder of its own in it. */
    private val folder: Path,
    /** A file to have the screen of the device recorded to while the flow runs. */
    private val recording: Path? = null,
    /** Makes what shows the flow, once there is a flow to show. */
    private val newView: () -> ResultView,
) {

    /** The recording of the screen during the flow that ran last, when one was asked for and made. */
    var recorded: FlowRun.Recording? = null
        private set

    /**
     * Whether the flow passed. What went wrong with one that did not is said under its commands.
     *
     * Throws [CliError] when there was nothing to show: the engine could not run a flow at all, such as on a
     * device it cannot connect to, or could not read this one.
     */
    fun run(flow: FlowPlan.Flow): Boolean {
        var view: ResultView? = null
        var progress: FlowProgress? = null
        val run = try {
            FlowRun.run(
                engine,
                FlowRun.Request(
                    device = device.id,
                    flow = flow.path.toFile(),
                    env = FlowEnv.forShard(FlowEnv.withShell(env), shardIndex = null),
                    artifacts = TestOutput.flowFolder(folder, flow.name, shardIndex = null),
                    options = options,
                    recording = recording,
                ),
                object : FlowRun.Listener {
                    override fun onFlow(flow: FlowRun.Flow) {
                        val listed = FlowProgress(flow, device.name)
                        progress = listed
                        view = newView().also { it.setState(UiState.Running(listed)) }
                    }

                    override fun onCommand(update: FlowRun.CommandUpdate) {
                        val listed = progress ?: return
                        // A command the flow was not listed with is none that is shown.
                        if (listed.update(update)) view?.setState(UiState.Running(listed))
                    }
                },
            )
        } catch (e: EngineApiException) {
            throw CliError(e.message.orEmpty())
        }
        recorded = run.recording
        if (run.passed) return true

        val error = run.error
        val shown = view ?: throw CliError(error?.detail ?: error?.message ?: "The flow failed")
        when {
            error == null -> Unit
            // The view shows which command failed. Why it did goes under it, with what may help.
            error.command != null -> {
                PrintUtils.err(error.message)
                error.hint?.let { PrintUtils.err(it) }
            }
            // The flow stopped for another reason, which is all there is left to show.
            else -> shown.setState(UiState.Error(error.detail ?: error.message))
        }
        return false
    }
}
