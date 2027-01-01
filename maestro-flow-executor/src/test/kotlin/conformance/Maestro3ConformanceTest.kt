package maestro.flowexecutor.conformance

import dev.mobile.devicecore.prototype.api.AbsentVia
import dev.mobile.devicecore.prototype.api.Device
import dev.mobile.devicecore.prototype.api.Resolution
import dev.mobile.devicecore.prototype.api.SearchedSurface
import dev.mobile.devicecore.prototype.api.StateEvidence
import dev.mobile.devicecore.prototype.api.StateOutcome
import kotlinx.coroutines.awaitCancellation
import maestro.flowexecutor.maestro3.deviceadapter.RecordingDevice
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs the contract's conformance suite against the Maestro 3 flow executor, on a device-core device that
 * records its calls and touches nothing.
 */
class Maestro3ConformanceTest : FlowExecutorConformanceTest<Device>() {
    override fun harness(): ConformanceHarness<Device> = Maestro3Harness()
}

/**
 * The Maestro 3 flow for each scenario, in the 3.0 syntax, and the device each is executed on.
 *
 * The device answers every call as done, but for three elements the flows name. A wait for "Missing" times out,
 * which is how a command fails in `SecondStepFails`, `CarriesOnAfterAFailure` and `FailsInsideACommand`. A wait
 * for "Late" times out the first time a device is asked and is answered after that, which is how the command
 * inside the retry of `RetryPassesAtSecondAttempt` fails once. A wait for "Never" does not answer until it is
 * cancelled, which is what `WaitsUntilCancelled` waits in. The device can always take a screenshot.
 */
class Maestro3Harness : ConformanceHarness<Device> {

    override val executor = Maestro3FlowExecutor()

    override fun device(): Device = RecordingDevice().apply {
        val waitsForTheLateElement = AtomicInteger()
        waitAnswers = { target ->
            val waitedFor = target.toString()
            when {
                NEVER_THERE in waitedFor -> awaitCancellation()
                MISSING in waitedFor -> timedOut(waitedFor, target.withinMs)
                THERE_THE_SECOND_TIME in waitedFor && waitsForTheLateElement.incrementAndGet() == 1 -> timedOut(waitedFor, target.withinMs)
                else -> RecordingDevice.reached(waitedFor)
            }
        }
    }

    /** What a wait for an element that is not on the screen answers, once the wait's time is up. */
    private fun timedOut(waitedFor: String, withinMs: Long): StateEvidence = RecordingDevice.reached(waitedFor).let { found ->
        found.copy(
            outcome = StateOutcome.TimedOut(AbsentVia.CAP_WHILE_QUIET, capMs = withinMs),
            seen = found.seen.copy(resolution = Resolution.Absent(SearchedSurface.WHOLE_SCREEN)),
            waitedMs = withinMs,
        )
    }

    override fun flow(scenario: ConformanceScenario): ScenarioFlow = when (scenario) {
        ConformanceScenario.Passes -> single(
            """
            - launchApp
            - tapOn: Continue
            """,
        )
        ConformanceScenario.SecondStepFails -> single(
            """
            - launchApp
            - assertVisible: $MISSING
            - tapOn: Continue
            """,
        )
        ConformanceScenario.LoopOfThreePasses -> single(
            """
            - repeat:
                times: 3
                commands:
                  - tapOn: Next
            """,
        )
        ConformanceScenario.SubflowUsedTwice -> ScenarioFlow(
            files = mapOf(
                MAIN to flowOf(
                    """
                    - runFlow: shared/sub.yaml
                    - runFlow: shared/sub.yaml
                    """,
                ),
                "shared/sub.yaml" to """
                    - tapOn: A
                    - repeat:
                        times: 2
                        commands:
                          - tapOn: B
                """.trimIndent() + "\n",
            ),
            main = MAIN,
        )
        ConformanceScenario.WaitsUntilCancelled -> single(
            """
            - assertVisible: $NEVER_THERE
            - tapOn: Continue
            """,
        )
        // `explode` is a command in no version of the syntax.
        ConformanceScenario.DoesNotLoad -> single(
            """
            - launchApp
            - explode
            """,
        )
        // `optional` is how a flow tells a command to carry on after a failure.
        ConformanceScenario.CarriesOnAfterAFailure -> single(
            """
            - launchApp
            - assertVisible:
                text: $MISSING
                optional: true
            - tapOn: Continue
            """,
        )
        ConformanceScenario.RetryPassesAtSecondAttempt -> single(
            """
            - retry:
                maxRetries: 1
                commands:
                  - assertVisible: $THERE_THE_SECOND_TIME
            """,
        )
        ConformanceScenario.FailsInsideACommand -> single(
            """
            - launchApp
            - repeat:
                times: 1
                commands:
                  - assertVisible: $MISSING
            - tapOn: Continue
            """,
        )
    }

    private fun single(commands: String) = ScenarioFlow(files = mapOf(MAIN to flowOf(commands)), main = MAIN)

    /** A flow file for the app `com.example` with [commands], which are written with any indent. */
    private fun flowOf(commands: String): String = "appId: com.example\n---\n" + commands.trimIndent() + "\n"

    private companion object {
        const val MAIN = "flow.yaml"

        /** The element whose wait times out. */
        const val MISSING = "Missing"

        /** The element whose wait times out the first time a device is asked, and is answered after that. */
        const val THERE_THE_SECOND_TIME = "Late"

        /** The element whose wait does not answer until it is cancelled. */
        const val NEVER_THERE = "Never"
    }
}
