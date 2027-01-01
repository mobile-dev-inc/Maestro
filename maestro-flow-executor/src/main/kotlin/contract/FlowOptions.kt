package maestro.flowexecutor.contract

import java.net.URI
import java.nio.file.Path

/**
 * The options of one execution. Every executor supports every option.
 *
 * @property env the external env for the flow, collected by the caller.
 * @property outputDir a folder for this execution alone, holding nothing else. The caller creates it before
 * it calls [FlowExecutor.execute]. The executor writes the artifact bundle and its `manifest.json` into it,
 * and writes nowhere else.
 * @property lines when set, only the top-level commands on these lines execute, and the hooks do not. The
 * lines refer to the top-level file, or to [FlowFile.text] when that is set, and the first line is line 1. A
 * top-level command is included when its first line is in the range.
 * @property appId the app under test, for a flow that names none.
 * @property screenshotEveryStep whether to take a screenshot at every step. Whatever this is set to, the
 * executor tries to capture a screenshot when a step that looks at the screen fails (see [ArtifactWritten]).
 * @property recordScreen whether to record the screen during the execution.
 * @property captureDeviceLogs whether to capture the device's logs during the execution.
 * @property scriptHttpProxy the proxy an executor sends every request a script makes with `http` through,
 * named by the URI's scheme, host and port, for example `http://proxy.example.com:8080`. Null means the
 * requests go out directly. It applies to script requests only, not to how the executor talks to the device.
 */
data class FlowOptions(
    val env: Map<String, String>,
    val outputDir: Path,
    val lines: IntRange? = null,
    val appId: String? = null,
    val screenshotEveryStep: Boolean = false,
    val recordScreen: Boolean = false,
    val captureDeviceLogs: Boolean = false,
    val scriptHttpProxy: URI? = null,
)
