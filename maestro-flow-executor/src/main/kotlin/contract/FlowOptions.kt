package maestro.flowexecutor.contract

import java.nio.file.Path

/**
 * The options of one execution. Every executor supports every option.
 *
 * @property env the external env for the flow, collected by the caller.
 * @property outputDir the directory the executor writes the execution's files to.
 * @property lines when set, only the top-level commands on these lines execute, and the hooks do not. The
 * lines refer to the top-level file, or to [FlowFile.text] when that is set. A top-level command is included
 * when its first line is in the range.
 * @property appId the app under test, for a flow that names none.
 * @property screenshotEveryStep whether to take a screenshot at every step. A failure's evidence is always
 * captured, whatever this is set to.
 * @property recordScreen whether to record the screen during the execution.
 * @property captureDeviceLogs whether to capture the device's logs during the execution.
 */
data class FlowOptions(
    val env: Map<String, String>,
    val outputDir: Path,
    val lines: IntRange? = null,
    val appId: String? = null,
    val screenshotEveryStep: Boolean = false,
    val recordScreen: Boolean = false,
    val captureDeviceLogs: Boolean = false,
)
