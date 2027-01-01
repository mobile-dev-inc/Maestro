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
                scenario.name == System.getProperty(OTHER_FLOW_SCENARIO_PROPERTY) ->
                    ScenarioFlow(files = mapOf("flow.script" to System.getProperty(OTHER_FLOW_PROPERTY)), main = "flow.script")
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
         * Optional. The name of a scenario for which the harness supplies the script in [OTHER_FLOW_PROPERTY]
         * in place of its own, to get that scenario's flow wrong in a particular way.
         */
        const val OTHER_FLOW_SCENARIO_PROPERTY = "maestro.conformance.otherFlowScenario"

        /** The script for [OTHER_FLOW_SCENARIO_PROPERTY]. */
        const val OTHER_FLOW_PROPERTY = "maestro.conformance.otherFlow"
    }
}
