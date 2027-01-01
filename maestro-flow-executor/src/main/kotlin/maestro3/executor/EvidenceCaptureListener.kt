package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.ScreenCapture
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind

/**
 * The shipped listener that keeps what was on screen when a step went wrong: a screenshot and a hierarchy for
 * a step that failed or ended with a warning, each a file of that step. A part the device could not give is
 * left out, and the step's outcome is what it was either way.
 *
 * Nothing is captured for a step the caller cancelled. Nothing is captured for a step of a command that never
 * touches the device, such as a `runScript`, though a step around one that failed gets its own. And nothing is
 * asked of a device once a step has found it gone.
 *
 * It is the first listener of an execution, so the device has been asked for the screen of a failed step before
 * any listener of the caller's hears that the step finished.
 *
 * @param capture asks the device for what is on screen now. It gives null when the device was still being asked
 * at the cap on a capture, and when the caller cancelled the execution meanwhile: nothing is kept then.
 * @param screenshot asks the device for a screenshot of what is on screen now, and for no hierarchy. It gives
 * null when [capture] would, and when the device could not take one.
 * @param artifacts where the files go.
 * @param everyStep whether to keep a screenshot of the screen as it is before every step, as the caller asks
 * with `captureFullArtifacts`. It is a screenshot and no hierarchy, and a step that then goes wrong has both its
 * own files and this one.
 * @param commandsThatNeverTouchTheDevice the names of the commands whose step never touches the device. Which
 * commands those are is a fact about commands, so the listener is told and keeps no command's name itself.
 */
internal class EvidenceCaptureListener(
    private val capture: suspend () -> ScreenCapture?,
    private val screenshot: suspend () -> ByteArray?,
    private val artifacts: ArtifactSink,
    private val everyStep: Boolean,
    private val commandsThatNeverTouchTheDevice: Set<String>,
) : FlowListener {

    /** The steps that are open and never touch the device. */
    private val stepsThatNeverTouchTheDevice = mutableSetOf<Int>()

    /** Whether the flow started. One that did not left no screen to keep at the end. */
    private var flowStarted = false

    /**
     * Whether a step has found the device gone. Only hooks execute after that, on the same device, so nothing
     * more is asked of it.
     */
    private var deviceGone = false

    override suspend fun onFlowStarted(event: FlowStarted) {
        flowStarted = true
    }

    override suspend fun onStepStarted(event: StepStarted) {
        if (event.name in commandsThatNeverTouchTheDevice) stepsThatNeverTouchTheDevice += event.stepId
        if (everyStep) screenshotTaken()?.let { keepScreenshot(it, event.stepId, "${stepName(event.stepId)}-before") }
    }

    /**
     * The failure of a step that failed or ended with a warning says whether the screen is kept: not for a
     * cancel, and not for a device that is gone, which is asked nothing more from then on.
     */
    override suspend fun onStepFinished(event: StepFinished) {
        val onTheDevice = !stepsThatNeverTouchTheDevice.remove(event.stepId)
        when (event.failure) {
            null, is Cancelled -> Unit
            is DeviceUnavailable -> deviceGone = true
            is ExpectationFailed, is AppCrashed, is FlowInvalid, is ScriptFailed, is InternalError ->
                if (onTheDevice) captured()?.let { keep(it, event.stepId, stepName(event.stepId)) }
        }
    }

    /**
     * Keeps a screenshot of the screen as the flow left it, when the caller asked for one of every step and the
     * flow started: a flow that did not load, or had no app, asked nothing of the device and is asked nothing
     * here. Whoever ends the execution calls it, once, before it asks whether the caller cancelled and before
     * the manifest is written: no event comes between the last step and `FlowFinished`, which is too late for a
     * file.
     */
    suspend fun captureAtTheEnd() {
        if (everyStep && flowStarted) screenshotTaken()?.let { keepScreenshot(it, stepId = null, AT_THE_END) }
    }

    /** What is on screen now, or null when the device is gone or [capture] gave nothing. */
    private suspend fun captured(): ScreenCapture? = if (deviceGone) null else capture()

    /** A screenshot of what is on screen now, or null when the device is gone or [screenshot] gave nothing. */
    private suspend fun screenshotTaken(): ByteArray? = if (deviceGone) null else screenshot()

    /** Puts what [captured] has in the bundle, as files of the step [stepId] named [name]. */
    private suspend fun keep(captured: ScreenCapture, stepId: Int, name: String) {
        captured.screenshotPng?.let { keepScreenshot(it, stepId, name) }
        captured.hierarchyJson?.let {
            artifacts.write(stepId, ArtifactKind.SCREEN_HIERARCHY, ArtifactFormat.JSON, name, it.toByteArray())
        }
    }

    /** @param stepId the step the screenshot belongs to, or null when it is the one at the end of the flow. */
    private suspend fun keepScreenshot(png: ByteArray, stepId: Int?, name: String) {
        artifacts.write(stepId, ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, name, png)
    }

    /** What the files of the step [stepId] are named: `step-` and the id in three digits. */
    private fun stepName(stepId: Int): String = "step-" + stepId.toString().padStart(STEP_DIGITS, '0')

    private companion object {
        const val STEP_DIGITS = 3

        /** The name of the screenshot of the screen as the flow left it. */
        const val AT_THE_END = "final"
    }
}
