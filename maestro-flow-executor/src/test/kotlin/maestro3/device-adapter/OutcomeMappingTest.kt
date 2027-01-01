package maestro.flowexecutor.maestro3.deviceadapter

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import dev.mobile.devicecore.prototype.api.AbsentVia
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.AppUnresponsive
import dev.mobile.devicecore.prototype.api.Crash
import dev.mobile.devicecore.prototype.api.DeviceEnvError
import dev.mobile.devicecore.prototype.api.EvidenceSource
import dev.mobile.devicecore.prototype.api.InjectionUnavailable
import dev.mobile.devicecore.prototype.api.Outcome
import dev.mobile.devicecore.prototype.api.Resolution
import dev.mobile.devicecore.prototype.api.ResolvedChannel
import dev.mobile.devicecore.prototype.api.SearchedSurface
import dev.mobile.devicecore.prototype.api.Sourced
import dev.mobile.devicecore.prototype.api.StateEvidence
import dev.mobile.devicecore.prototype.api.StateOutcome
import dev.mobile.devicecore.prototype.api.TargetId
import dev.mobile.devicecore.prototype.api.absent
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.FailureCodes.APP_UNRESPONSIVE
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.maestro3.commands.AssertNotVisibleStep
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.DeviceStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.APP_LAUNCH_FAILED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.COMMAND_UNSUPPORTED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.DEVICE_TRANSPORT_FAILED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_BLOCKED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_STILL_VISIBLE
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCREEN_UNREADABLE
import maestro.flowexecutor.maestro3.commands.TakeScreenshotStep
import maestro.flowexecutor.maestro3.commands.TapAtPointStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.commands.point
import maestro.flowexecutor.maestro3.commands.selector
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import kotlin.reflect.KClass
import dev.mobile.devicecore.prototype.api.AppCrashed as DeviceCoreAppCrashed

/**
 * What each thing device-core can answer or throw becomes: the failure's type and its code. One case per row of
 * the design's mapping table, each through the adapter's `perform` on a device that answers or throws it.
 */
class OutcomeMappingTest {
    private val device = RecordingDevice()
    private val adapter = DeviceCoreAdapter(device, platform = null)

    @Test
    fun `an action that acted and a state that was reached are Passed`() {
        assertThat(outcomeOf(TAP)).isEqualTo(StepOutcome.Passed)
        assertThat(outcomeOf(SEE)).isEqualTo(StepOutcome.Passed)
        assertThat(outcomeOf(GONE)).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `an absent element or a wait for presence that timed out is ExpectationFailed, element not found`() {
        device.tapAnswers = {
            RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Absent(AbsentVia.CAP_WHILE_QUIET, capMs = it.withinMs))
        }
        device.waitAnswers = { timedOut(it.toString(), capMs = it.withinMs, Resolution.Absent(SearchedSurface.WHOLE_SCREEN)) }

        assertFailure(TAP, ExpectationFailed::class, ELEMENT_NOT_FOUND)
        assertFailure(SEE, ExpectationFailed::class, ELEMENT_NOT_FOUND)
    }

    /**
     * A wait that timed out is one code whatever its last look saw, and the message says which it was. The
     * evidence is built from the same look, so the two agree.
     */
    @Test
    fun `an assertion that timed out with nothing found says the element was not found`() {
        device.waitAnswers = { timedOut(it.toString(), capMs = it.withinMs, Resolution.Absent(SearchedSurface.WHOLE_SCREEN)) }

        val failure = failureOf(SEE)

        assertThat(failure.code).isEqualTo(ELEMENT_NOT_FOUND)
        assertThat(failure.message.lowercase()).contains("not found")
        assertThat(failure.message).contains("5000 ms")
    }

    /** `SEE` waits for the element to stop moving, which is what an assertion asks for unless the flow says otherwise. */
    @Test
    fun `an assertion that timed out on an element still moving says it was found and was not still`() {
        device.waitAnswers = { timedOut(it.toString(), capMs = it.withinMs, Resolution.Resolved(ResolvedChannel.TEXT)) }

        val failure = failureOf(SEE)

        assertThat(failure.code).isEqualTo(ELEMENT_NOT_FOUND)
        assertThat(failure.message.lowercase()).contains("was found")
        assertThat(failure.message.lowercase()).contains("not still")
        assertThat(failure.message.lowercase()).doesNotContain("not found")
    }

    @Test
    fun `an assertion that timed out on an element that is not on screen says it was found and was not visible`() {
        device.waitAnswers = { timedOut(it.toString(), capMs = it.withinMs, Resolution.Resolved(ResolvedChannel.TEXT)) }

        val failure = failureOf(AssertVisibleStep(element(text = "A", stable = false)))

        assertThat(failure.code).isEqualTo(ELEMENT_NOT_FOUND)
        assertThat(failure.message.lowercase()).contains("was found")
        assertThat(failure.message.lowercase()).contains("not visible")
        assertThat(failure.message.lowercase()).doesNotContain("not found")
    }

    @Test
    fun `an assertion that timed out on several elements says how many matched`() {
        device.waitAnswers = { timedOut(it.toString(), capMs = it.withinMs, Resolution.Ambiguous(count = 3)) }

        val failure = failureOf(SEE)

        assertThat(failure.code).isEqualTo(ELEMENT_NOT_FOUND)
        assertThat(failure.message.lowercase()).contains("3 elements matched")
        assertThat(failure.message.lowercase()).doesNotContain("not found")
    }

    @Test
    fun `a wait for absence that timed out is ExpectationFailed, element still visible`() {
        device.waitAnswers = {
            timedOut(it.toString(), capMs = it.withinMs, RecordingDevice.reached(it.toString()).seen.resolution)
        }

        assertFailure(GONE, ExpectationFailed::class, ELEMENT_STILL_VISIBLE)
    }

    @Test
    fun `a blocked element is ExpectationFailed, element blocked`() {
        device.tapAnswers = {
            RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Blocked("another element is in front of it"))
        }

        assertFailure(TAP, ExpectationFailed::class, ELEMENT_BLOCKED)
    }

    /** device-core answers `Blocked` to typing when no field has focus, and types nothing. No element was looked for. */
    @Test
    fun `typing with no field in focus is ExpectationFailed, and says the text was not typed`() {
        device.typeAnswers = {
            RecordingDevice.acted("keyboard").copy(outcome = Outcome.Blocked("no field holds keyboard focus"))
        }

        val failure = failureOf(InputTextStep("hello"))

        assertThat(failure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(failure.code).isEqualTo(ELEMENT_BLOCKED)
        assertThat(failure.message.lowercase()).contains("not typed")
        assertThat(failure.message).contains("no field holds keyboard focus")
        assertThat(failure.message.lowercase()).doesNotContain("was found")
    }

    /** device-core answers `Blocked` to a tap at a point when no window of the app is in front, and taps nothing. */
    @Test
    fun `a tap at a point with no app in front is ExpectationFailed, and says the point was not tapped`() {
        device.pointTapAnswers = {
            RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Blocked("no window of the app is in the foreground"))
        }

        val failure = failureOf(TapAtPointStep(point(xPercent = 50.0, yPercent = 25.0)))

        assertThat(failure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(failure.code).isEqualTo(ELEMENT_BLOCKED)
        assertThat(failure.message.lowercase()).contains("not tapped")
        assertThat(failure.message).contains("no window of the app is in the foreground")
        assertThat(failure.message.lowercase()).doesNotContain("was found")
    }

    /** The words are for a tap on an element only: it looked for one, and device-core says what was in its way. */
    @Test
    fun `a blocked element's message says it was found, and what device-core says blocked it`() {
        device.tapAnswers = {
            RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Blocked("another element is in front of it"))
        }

        val failure = failureOf(TAP)

        assertThat(failure.message.lowercase()).contains("was found")
        assertThat(failure.message).contains("another element is in front of it")
    }

    @Test
    fun `a screen that cannot be read or injected into is ExpectationFailed, screen unreadable`() {
        device.tapAnswers = {
            RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Unavailable("the screen could not be read"))
        }
        device.waitAnswers = {
            RecordingDevice.reached(it.toString()).copy(outcome = StateOutcome.Unavailable("the screen could not be read"))
        }
        assertFailure(TAP, ExpectationFailed::class, SCREEN_UNREADABLE)
        assertFailure(SEE, ExpectationFailed::class, SCREEN_UNREADABLE)
        assertFailure(GONE, ExpectationFailed::class, SCREEN_UNREADABLE)

        device.tapAnswers = { throw InjectionUnavailable("the app was not prepared for a tap") }
        assertFailure(TAP, ExpectationFailed::class, SCREEN_UNREADABLE)
    }

    /** device-core says why in words a person can act on, the same words for a tap and for a wait. */
    @Test
    fun `a screen that could not be read says what device-core says stopped the read`() {
        val reason = "a web page on the screen could not be read"
        device.tapAnswers = { RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Unavailable(reason)) }
        device.waitAnswers = { RecordingDevice.reached(it.toString()).copy(outcome = StateOutcome.Unavailable(reason)) }

        listOf(TAP, SEE, GONE).forEach { step -> assertWithMessage("the message of $step").that(failureOf(step).message).contains(reason) }
    }

    @Test
    fun `an element that was not found says how long it was looked for`() {
        device.tapAnswers = {
            RecordingDevice.acted(it.toString()).copy(outcome = Outcome.Absent(AbsentVia.CAP_WHILE_QUIET, capMs = it.withinMs))
        }

        val failure = failureOf(TAP)

        assertThat(failure.message.lowercase()).contains("not found")
        assertThat(failure.message).contains("5000 ms")
    }

    /** The message is what was thrown says of itself. Where it says nothing, the failure still has to say something. */
    @Test
    fun `a failure device-core threw with no message is named for what was thrown`() {
        device.tapAnswers = { throw IOException() }

        assertThat(failureOf(TAP).message).isEqualTo("IOException")
    }

    @Test
    fun `a launch that fails is ExpectationFailed, app launch failed`() {
        device.launchAnswers = {
            throw DeviceEnvError.OperationFailed("launchApp", NO_DIAGNOSTIC, "no app with that id is installed")
        }

        assertFailure(LAUNCH, ExpectationFailed::class, APP_LAUNCH_FAILED)
    }

    /** device-core reports a launch the transport stopped as its own error, with what the transport threw as the cause. */
    @Test
    fun `a launch that fails on the transport is DeviceUnavailable, device transport failed`() {
        device.launchAnswers = {
            throw DeviceEnvError.TransportFailure("launchApp", IOException("the device is not reachable"))
        }

        assertFailure(LAUNCH, DeviceUnavailable::class, DEVICE_TRANSPORT_FAILED)
    }

    @Test
    fun `a crashed app and an unresponsive app are AppCrashed, with different codes`() {
        device.tapAnswers = { throw DeviceCoreAppCrashed(CRASH) }
        assertFailure(TAP, AppCrashed::class, APP_CRASHED)

        device.tapAnswers = {
            throw AppUnresponsive(attributedTo = "tap", waitedMs = 5000, trace = Sourced(null, EvidenceSource.UNAVAILABLE))
        }
        assertFailure(TAP, AppCrashed::class, APP_UNRESPONSIVE)
    }

    /**
     * device-core's own messages for these two speak to the Kotlin code that called it: "ask the crash for the
     * platform's report, or launch the app again", and "Screen.tap isn't built for this platform yet". Whoever
     * reads the failure wrote a flow.
     */
    @Test
    fun `a crashed app's message names the app and says it crashed, with none of device-core's advice`() {
        device.tapAnswers = { throw DeviceCoreAppCrashed(CRASH) }

        val message = failureOf(TAP).message.lowercase()

        assertThat(message).contains("com.example")
        assertThat(message).contains("crashed")
        assertThat(message).doesNotContain("ask the crash")
    }

    @Test
    fun `a command that is not built says so without naming device-core's member, which is in the detail`() {
        device.tapAnswers = { throw NotImplementedError("Screen.tap isn't built for this platform yet") }

        val failure = failureOf(TAP)

        assertThat(failure.message.lowercase()).contains("command")
        assertThat(failure.message.lowercase()).contains("not built")
        assertThat(failure.message.lowercase()).doesNotContain("screen.tap")
        assertThat(failure.detail).isEqualTo("Screen.tap isn't built for this platform yet")
    }

    @Test
    fun `a command the target does not support is FlowInvalid, command unsupported`() {
        device.tapAnswers = { throw NotImplementedError("tap is not built for this target") }
        assertFailure(TAP, FlowInvalid::class, COMMAND_UNSUPPORTED)

        device.tapAnswers = { throw DeviceEnvError.UnsupportedOnTarget("tap", TargetId("a-target")) }
        assertFailure(TAP, FlowInvalid::class, COMMAND_UNSUPPORTED)
    }

    @Test
    fun `any other environment error or a lost connection is DeviceUnavailable`() {
        device.tapAnswers = { throw DeviceEnvError.OperationFailed("tap", NO_DIAGNOSTIC, "the device did not take the tap") }
        assertFailure(TAP, DeviceUnavailable::class, DEVICE_UNAVAILABLE)

        device.tapAnswers = { throw IOException("the connection to the device was lost") }
        assertFailure(TAP, DeviceUnavailable::class, DEVICE_UNAVAILABLE)
    }

    /**
     * Only a launch that failed says something of the app. From any other step, a screenshot step included, the
     * device did not do what it was asked.
     */
    @Test
    fun `an operation that failed in any step but a launch is DeviceUnavailable`() {
        val failed = DeviceEnvError.OperationFailed("an operation", NO_DIAGNOSTIC, "the device did not do it")
        device.tapAnswers = { throw failed }
        device.pointTapAnswers = { throw failed }
        device.waitAnswers = { throw failed }
        device.typeAnswers = { throw failed }
        device.screenshotAnswers = { throw failed }

        listOf(TAP, TapAtPointStep(point(xPercent = 50.0, yPercent = 25.0)), SEE, GONE, InputTextStep("hello"), TakeScreenshotStep("home"))
            .forEach { assertFailure(it, DeviceUnavailable::class, DEVICE_UNAVAILABLE) }
    }

    /** Wherever the transport fails, the device is the problem: a tap, a wait and typing, as well as a launch. */
    @Test
    fun `a transport failure in any device call is DeviceUnavailable, device transport failed`() {
        device.tapAnswers = { throw DeviceEnvError.TransportFailure("tap", IOException("the device is not reachable")) }
        device.waitAnswers = { throw DeviceEnvError.TransportFailure("waitFor", IOException("the device is not reachable")) }
        device.typeAnswers = { throw DeviceEnvError.TransportFailure("type", IOException("the device is not reachable")) }

        assertFailure(TAP, DeviceUnavailable::class, DEVICE_TRANSPORT_FAILED)
        assertFailure(SEE, DeviceUnavailable::class, DEVICE_TRANSPORT_FAILED)
        assertFailure(InputTextStep("hello"), DeviceUnavailable::class, DEVICE_TRANSPORT_FAILED)
    }

    /**
     * The adapter maps what device-core is known to throw and nothing else. A throw nobody expected is not the
     * device being unavailable: it leaves `perform` as it is, and the step that called it makes it an
     * `InternalError`.
     */
    @Test
    fun `a throw nobody expected comes out of perform as thrown`() {
        device.tapAnswers = { throw IllegalStateException("a bug") }
        device.launchAnswers = { throw IllegalArgumentException("another bug") }

        assertThrows<IllegalStateException> { outcomeOf(TAP) }
        assertThrows<IllegalArgumentException> { outcomeOf(LAUNCH) }
    }

    private fun assertFailure(step: DeviceStep, type: KClass<out Failure>, code: String) {
        val failure = failureOf(step)

        assertWithMessage("the failure of $step").that(failure).isInstanceOf(type.java)
        assertWithMessage("the code of $step's failure").that(failure.code).isEqualTo(code)
    }

    private fun failureOf(step: DeviceStep): Failure {
        val outcome = outcomeOf(step)

        assertWithMessage("the outcome of $step").that(outcome).isInstanceOf(StepOutcome.Failed::class.java)
        return (outcome as StepOutcome.Failed).failure
    }

    private fun outcomeOf(step: DeviceStep): StepOutcome = runBlocking { adapter.perform(step) }.outcome

    /** The evidence of a wait whose state did not hold in time, with what the last look found. */
    private fun timedOut(target: String, capMs: Long, lastLook: Resolution): StateEvidence {
        val reached = RecordingDevice.reached(target)
        return reached.copy(
            outcome = StateOutcome.TimedOut(AbsentVia.CAP_WHILE_QUIET, capMs),
            seen = reached.seen.copy(resolution = lastLook),
            waitedMs = capMs,
        )
    }

    private companion object {
        val TAP = TapOnStep(element(text = "A"))
        val SEE = AssertVisibleStep(element(text = "A"))
        val GONE = AssertNotVisibleStep(selector(text = "A").absent(0))
        val LAUNCH = LaunchAppStep(AppId("com.example"))

        /** An operation that failed and left nothing to debug it with. */
        val NO_DIAGNOSTIC = Sourced<dev.mobile.devicecore.prototype.api.Diagnostic>(null, EvidenceSource.UNAVAILABLE)

        val CRASH = object : Crash {
            override val appId = AppId("com.example")

            override suspend fun report(timeoutMs: Long): String? = null
        }
    }
}
