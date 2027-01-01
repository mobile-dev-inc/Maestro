package maestro.flowexecutor.maestro3.executor

import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.ScreenCapture
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind

/**
 * The shipped listener that keeps what was on screen when a step went wrong: a screenshot and a hierarchy for
 * a step that failed or ended with a warning, each a file of that step. When the device could not give them, nothing is kept, and the
 * step's outcome is what it was either way.
 *
 * Nothing is captured for a step the caller cancelled, nor for a `runScript`, which never touches the device,
 * and nothing is asked of a device that is gone. A step around any of those that failed still gets its own.
 *
 * It is the first listener of an execution, so the device has been asked for the screen of a failed step before
 * any listener of the caller's hears that the step finished.
 *
 * @param capture asks the device for what is on screen now.
 * @param artifacts where the files go.
 * @param capMs how long one capture may take, in milliseconds. One that is still going then is cut off, and
 * nothing is kept of it.
 */
internal class EvidenceCaptureListener(
    private val capture: suspend () -> ScreenCapture,
    private val artifacts: ArtifactSink,
    private val capMs: Long,
) : FlowListener {

    /** The steps that are open and never touch the device. */
    private val offTheDevice = mutableSetOf<Int>()

    override suspend fun onStepStarted(event: StepStarted) {
        if (event.name == RUN_SCRIPT) offTheDevice += event.stepId
    }

    override suspend fun onStepFinished(event: StepFinished) {
        if (offTheDevice.remove(event.stepId)) return
        val wentWrong = when (val outcome = event.outcome) {
            is StepOutcome.Failed -> onScreen(outcome.failure)
            is StepOutcome.Warned -> onScreen(outcome.failure)
            is StepOutcome.Passed, is StepOutcome.Skipped -> false
        }
        if (wentWrong) withTimeoutOrNull(capMs) { capture() }?.let { keep(it, event.stepId, "step-${threeDigits(event.stepId)}") }
    }

    /** Whether the screen says anything about [failure], and can be asked for. */
    private fun onScreen(failure: Failure): Boolean = when (failure) {
        is Cancelled, is DeviceUnavailable -> false
        is ExpectationFailed, is AppCrashed, is FlowInvalid, is ScriptFailed, is InternalError -> true
    }

    /** Puts what [captured] has in the bundle, as files of the step [stepId] named [name]. */
    private suspend fun keep(captured: ScreenCapture, stepId: Int, name: String) {
        val screenshot = captured.screenshotPng ?: return
        val hierarchy = captured.hierarchyJson ?: return
        artifacts.write(stepId, ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, name, screenshot)
        artifacts.write(stepId, ArtifactKind.SCREEN_HIERARCHY, ArtifactFormat.JSON, name, hierarchy.toByteArray())
    }

    /** [stepId] as the three digits a step's files are named with. */
    private fun threeDigits(stepId: Int): String = stepId.toString().padStart(STEP_DIGITS, '0')

    private companion object {
        const val STEP_DIGITS = 3

        /** The one command that never touches the device, so the screen says nothing about how it ended. */
        const val RUN_SCRIPT = "runScript"
    }
}
