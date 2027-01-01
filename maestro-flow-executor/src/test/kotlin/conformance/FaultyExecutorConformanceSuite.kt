package maestro.flowexecutor.conformance

import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/**
 * Runs the conformance suite against the scripted executor with the fault a system property names. The
 * normal build skips it, because most of its tests are meant to fail. [ConformanceSuiteCatchesFaultsTest]
 * runs it once per fault and checks which tests fail.
 */
@EnabledIfSystemProperty(named = FaultyExecutorConformanceSuite.FAULT_PROPERTY, matches = ".+")
class FaultyExecutorConformanceSuite : FlowExecutorConformanceTest<FakeDevice>() {

    override fun harness(): ConformanceHarness<FakeDevice> {
        val scripted = ScriptedHarness(Fault.valueOf(System.getProperty(FAULT_PROPERTY)))
        val mistaken = System.getProperty(MISTAKEN_SCENARIO_PROPERTY)?.let { ConformanceScenario.valueOf(it) }
        return object : ConformanceHarness<FakeDevice> by scripted {
            override fun flow(scenario: ConformanceScenario): ScenarioFlow = when {
                scenario == ConformanceScenario.SecondStepFails && System.getProperty(NESTED_FAILURE_PROPERTY) != null ->
                    ScenarioFlow(files = mapOf("flow.script" to "pass\nloop 1 fail\npass\n"), main = "flow.script")
                scenario != mistaken -> scripted.flow(scenario)
                // A flow that ends without starting a step, so the cancel scenario ends the same way every time.
                scenario == ConformanceScenario.WaitsUntilCancelled -> scripted.flow(ConformanceScenario.DoesNotLoad)
                else -> scripted.flow(ConformanceScenario.Passes)
            }
        }
    }

    companion object {
        /** The name of the [Fault] the executor has. */
        const val FAULT_PROPERTY = "maestro.conformance.fault"

        /**
         * Optional. The name of a scenario for which the harness supplies the wrong flow: the one that does not
         * load for the cancel scenario, and the one that passes for any other.
         */
        const val MISTAKEN_SCENARIO_PROPERTY = "maestro.conformance.mistakenScenario"

        /**
         * Optional. When set, the harness's `SecondStepFails` flow fails inside a loop, so its second command
         * holds another command, which the scenario does not allow.
         */
        const val NESTED_FAILURE_PROPERTY = "maestro.conformance.nestedFailure"
    }
}
