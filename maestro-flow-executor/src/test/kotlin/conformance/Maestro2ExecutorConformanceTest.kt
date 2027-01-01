package maestro.flowexecutor.conformance

import maestro.Maestro
import maestro.flowexecutor.maestro2.FakeDevices
import maestro.flowexecutor.maestro2.Maestro2FlowExecutor

/** Runs the conformance suite against the Maestro 2 executor, with an in-process fake device. */
class Maestro2ExecutorConformanceTest : FlowExecutorConformanceTest<Maestro>() {
    override fun harness(): ConformanceHarness<Maestro> = Maestro2Harness()
}

/**
 * The Maestro 2 executor's flow for each scenario, as 2.x YAML.
 *
 * The flows do more than their scenarios ask, so that the suite also sees what no scenario names: a flow
 * `env` and a `runFlow` `env`, both of which make the executor insert a command the file does not contain,
 * hooks at the top level and in a subflow, and a loop and inline commands inside a subflow.
 */
class Maestro2Harness : ConformanceHarness<Maestro> {

    /** No lookup timeout: the fake device's screen never changes, so waiting for a missing element only slows the suite. */
    override val executor = Maestro2FlowExecutor(lookupTimeoutMs = 0, optionalLookupTimeoutMs = 0)

    /**
     * Every device can wait until cancelled, and does so only when a flow opens
     * [FakeDevices.LINK_THAT_NEVER_OPENS]. Every device also shows [FakeDevices.TEXT_THAT_APPEARS_LATER] only
     * after a first failure, which only the retry's flow looks for. So the harness need not know which
     * scenario a device is for.
     */
    override fun device(): Maestro = FakeDevices.device()

    override fun flow(scenario: ConformanceScenario): ScenarioFlow = when (scenario) {
        ConformanceScenario.Passes -> single(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              GREETING: ${FakeDevices.VISIBLE_TEXT}
            onFlowStart:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - launchApp
            - assertVisible: ${'$'}{GREETING}
            """,
        )
        ConformanceScenario.SecondStepFails -> single(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertVisible: Not on the screen
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        ConformanceScenario.LoopOfThreePasses -> single(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - repeat:
                times: 3
                commands:
                  - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        // The subflow's start hook presses back and does not assert: Orchestra executes a subflow's commands only
        // when its start hook changed something on the device, and skips them after a hook of assertions alone.
        ConformanceScenario.SubflowUsedTwice -> ScenarioFlow(
            files = mapOf(
                MAIN to """
                    appId: ${FakeDevices.APP_ID}
                    ---
                    - runFlow: shared/sub.yaml
                    - runFlow:
                        file: shared/sub.yaml
                        env:
                          GREETING: ${FakeDevices.VISIBLE_TEXT}
                """.trimIndent(),
                "shared/sub.yaml" to """
                    appId: ${FakeDevices.APP_ID}
                    env:
                      INSIDE: ${FakeDevices.VISIBLE_TEXT}
                    onFlowStart:
                      - back
                    ---
                    - assertVisible: ${'$'}{INSIDE}
                    - repeat:
                        times: 2
                        commands:
                          - runFlow:
                              env:
                                INLINE: ${FakeDevices.VISIBLE_TEXT}
                              commands:
                                - assertVisible: ${'$'}{INLINE}
                """.trimIndent(),
            ),
            main = MAIN,
        )
        ConformanceScenario.WaitsUntilCancelled -> single(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - openLink: ${FakeDevices.LINK_THAT_NEVER_OPENS}
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        ConformanceScenario.CarriesOnAfterAFailure -> single(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertVisible:
                text: Not on the screen
                optional: true
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        // The text is not on the screen at the first attempt and is there at the second: see the fake device.
        ConformanceScenario.RetryPassesAtSecondAttempt -> single(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - retry:
                maxRetries: 1
                commands:
                  - assertVisible: ${FakeDevices.TEXT_THAT_APPEARS_LATER}
            """,
        )
        ConformanceScenario.FailsInsideACommand -> single(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - repeat:
                times: 1
                commands:
                  - assertVisible: Not on the screen
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        ConformanceScenario.DoesNotLoad -> single(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - explode: now
            """,
        )
    }

    private fun single(text: String) = ScenarioFlow(files = mapOf(MAIN to text.trimIndent()), main = MAIN)

    private companion object {
        const val MAIN = "flow.yaml"
    }
}
