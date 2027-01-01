package maestro.flowexecutor.maestro3.executor

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.Device
import kotlinx.coroutines.runBlocking
import maestro.flowexecutor.conformance.RecordingFlowListener
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.inWorkspace
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.deviceadapter.RecordingDevice
import maestro.flowexecutor.maestro3.interpreter.Clock
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * What `Maestro3FlowExecutor` does with what it is constructed with. Every case goes in as a client does: the
 * public executor, a device-core device, and nothing put over a port. The behaviour cases build the execution
 * themselves, with a fake device port, so they do not pass through the executor's own wiring.
 */
class Maestro3FlowExecutorTest {

    @Test
    fun `the executor stamps every event with the clock it was given`() {
        val noon = Instant.parse("2027-01-01T12:00:00Z")

        val executed = executeOn(RecordingDevice(), Maestro3FlowExecutor(clock = Clock { noon }), ONE_TAP)

        assertThat(executed.verdict).isEqualTo(Verdict.Passed)
        assertThat(executed.stamps).containsExactly(noon, noon, noon, noon)
    }

    /**
     * The stamps are held between two readings of the system's time, one on each side of the call. Both bounds
     * are inclusive and read on the clock the executor reads, so a slow machine does not fail it. A default clock
     * that gives any fixed time does, whichever side of now it is on. The case leans on one thing: the system's
     * time is not set back while it executes.
     */
    @Test
    fun `an executor given no clock stamps events with the time it is`() {
        val before = Instant.now()

        val executed = executeOn(RecordingDevice(), Maestro3FlowExecutor(), ONE_TAP)

        val after = Instant.now()
        assertThat(executed.verdict).isEqualTo(Verdict.Passed)
        assertThat(executed.stamps).hasSize(ONE_TAP_EVENTS)
        assertThat(executed.stamps.filter { it < before || it > after }).isEmpty()
    }

    /** The script is evaluated by the script engine the executor built, and what it gives is typed on the device. */
    @Test
    fun `a script reads the platform the executor was told its device has`() {
        val device = RecordingDevice()
        val executor =
            Maestro3FlowExecutor(platformOf = { if (it === device) DevicePlatform.Ios else DevicePlatform.Android })

        val executed = executeOn(device, executor, TYPES_THE_PLATFORM)

        assertThat(executed.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.calls).contains("keyboard.type(ios)")
    }

    @Test
    fun `a script reads unknown as the platform when the executor was told of none`() {
        val device = RecordingDevice()

        val executed = executeOn(device, Maestro3FlowExecutor(), TYPES_THE_PLATFORM)

        assertThat(executed.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.calls).contains("keyboard.type(unknown)")
    }

    /** What one call of `execute` came to: the result's verdict, and the events a listener of the caller's got. */
    private class Executed(val verdict: Verdict, val events: List<FlowEvent>) {
        /** The time on every event that has one, in the order the events came. */
        val stamps: List<Instant>
            get() = events.mapNotNull { event ->
                when (event) {
                    is FlowStarted -> event.startedAt
                    is StepStarted -> event.startedAt
                    is StepFinished -> event.finishedAt
                    is FlowFinished -> event.finishedAt
                    is ArtifactWritten -> null
                }
            }
    }

    /** Executes [flow], saved as a file in a workspace of its own, through [executor] on [device]. */
    private fun executeOn(device: Device, executor: Maestro3FlowExecutor, flow: String): Executed =
        inWorkspace(mapOf("flow.yaml" to flow)) { workspace ->
            inWorkspace(emptyMap()) { outputDir ->
                val listener = RecordingFlowListener()
                val result = runBlocking {
                    executor.execute(
                        flowFile = FlowFile(workspace.resolve("flow.yaml"), workspace),
                        device = device,
                        options = FlowOptions(env = emptyMap(), outputDir = outputDir),
                        listeners = listOf(listener),
                    )
                }
                Executed(result.verdict, listener.events)
            }
        }

    private companion object {
        const val ONE_TAP = """
            appId: com.example
            ---
            - tapOn: A
        """

        /** `FlowStarted`, the tap's `StepStarted` and `StepFinished`, and `FlowFinished`. */
        const val ONE_TAP_EVENTS = 4

        const val TYPES_THE_PLATFORM = """
            appId: com.example
            ---
            - inputText: ${'$'}{maestro.platform}
        """
    }
}
