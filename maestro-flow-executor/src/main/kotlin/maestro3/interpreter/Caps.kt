package maestro.flowexecutor.maestro3.interpreter

/**
 * How long each stage of teardown may take, in milliseconds. A stage that is still going at its cap is cut
 * off, so an execution always ends, unless a listener never returns: a call to a listener is never cut off.
 *
 * @property onFlowCompleteMs one `onFlowComplete` hook: the top-level flow's, and that of each `runFlow` file.
 * @property stopOpenMs stopping what the flow left open.
 * @property crashCheckMs asking whether the app crashed.
 * @property closeScriptsMs closing the script engine.
 * @property finishArtifactsMs finishing the artifacts and writing the manifest.
 * @property captureMs one capture of the screen for a failed step.
 */
internal class Caps(
    val onFlowCompleteMs: Long = 120_000,
    val stopOpenMs: Long = 15_000,
    val crashCheckMs: Long = 15_000,
    val closeScriptsMs: Long = 5_000,
    val finishArtifactsMs: Long = 15_000,
    val captureMs: Long = 10_000,
)
