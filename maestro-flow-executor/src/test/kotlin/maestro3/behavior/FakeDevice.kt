package maestro.flowexecutor.maestro3.behavior

import dev.mobile.devicecore.prototype.api.AppId
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.interpreter.Performed
import maestro.flowexecutor.maestro3.interpreter.ScreenCapture
import maestro.flowexecutor.maestro3.interpreter.StepDevice
import maestro.flowexecutor.maestro3.interpreter.StepEvidence
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The device of a behaviour test: a function from a step to its outcome. It keeps every step it is given.
 *
 * A step is a plain value, so the usual way to make one is to list the steps that do not pass, each with its
 * outcome. A step that is not listed passes. A case that needs more, such as a different answer the second
 * time, a step that never returns (`awaitCancellation()`), one that throws or one that cancels the execution
 * while it is in flight (`cancel.now()`, see [Cancel]), gives the function itself: `FakeDevice { step -> ... }`.
 *
 * The device port has more than `perform`, and a function from a step to an outcome cannot say what those
 * methods do. [crashed], [screen], [evidence] and [stopping] are for them. Each has one plain default, and a
 * case sets one only when it is about that method.
 *
 * @param answer what each step gives. What it throws comes out of `perform` as it is.
 */
internal class FakeDevice(private val answer: suspend (DeviceStep) -> StepOutcome) : StepDevice {

    /** A device on which each step listed gives its outcome and every other step passes. */
    constructor(vararg answers: Pair<DeviceStep, StepOutcome>) : this(listed(answers.toMap()))

    private val performed = CopyOnWriteArrayList<DeviceStep>()
    private val called = CopyOnWriteArrayList<String>()

    /** Every step performed, in order. The look of a condition is one too. */
    val steps: List<DeviceStep>
        get() = performed.toList()

    /** The port's methods as they were called, in order: "perform", "captureScreen", "captureScreenshot", "crash", "stopOpen". */
    val calls: List<String>
        get() = called.toList()

    /** How many times the screen was captured, as a screenshot alone or with its hierarchy. */
    val captures: Int
        get() = called.count { it == CAPTURE_SCREEN || it == CAPTURE_SCREENSHOT }

    /** What `crash()` gives. The app it was asked about is the last of [crashAskedAbout]. */
    var crashed: suspend () -> AppCrashed? = { null }

    /** The app each call of `crash()` asked about, in order. */
    val crashAskedAbout: List<AppId>
        get() = askedAbout.toList()

    private val askedAbout = CopyOnWriteArrayList<AppId>()

    /** What `captureScreen()` gives. `captureScreenshot()` gives its screenshot. */
    var screen: suspend () -> ScreenCapture = { ScreenCapture(PNG_1X1, "{}") }

    /** The evidence a step comes back with. */
    var evidence: (DeviceStep) -> StepEvidence? = { null }

    /** What `stopOpen()` does. */
    var stopping: suspend () -> Unit = {}

    override var platform: DevicePlatform? = DevicePlatform.Android

    /** A screenshot step that passes comes back with [PNG_1X1], as it would from a real device. */
    override suspend fun perform(step: DeviceStep): Performed {
        called += PERFORM
        performed += step
        val outcome = answer(step)
        val screenshot = PNG_1X1.takeIf { step is TakeScreenshotStep && outcome == StepOutcome.Passed }
        return Performed(outcome, evidence(step), screenshot)
    }

    override suspend fun captureScreen(): ScreenCapture {
        called += CAPTURE_SCREEN
        return screen()
    }

    override suspend fun captureScreenshot(): ByteArray? {
        called += CAPTURE_SCREENSHOT
        return screen().screenshotPng
    }

    override suspend fun crash(appId: AppId): AppCrashed? {
        called += "crash"
        askedAbout += appId
        return crashed()
    }

    override suspend fun stopOpen() {
        called += "stopOpen"
        stopping()
    }

    private companion object {
        const val PERFORM = "perform"
        const val CAPTURE_SCREEN = "captureScreen"
        const val CAPTURE_SCREENSHOT = "captureScreenshot"
    }
}

/** A PNG of one pixel: what a fake gives where a real device gives a screenshot. */
val PNG_1X1: ByteArray = Base64.getDecoder().decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==",
)

private fun listed(answers: Map<DeviceStep, StepOutcome>): suspend (DeviceStep) -> StepOutcome =
    { step -> answers[step] ?: StepOutcome.Passed }
