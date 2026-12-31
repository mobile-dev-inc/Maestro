package maestro.flow.contract.conformance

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
            override fun flow(scenario: ConformanceScenario): ScenarioFlow =
                scripted.flow(if (scenario == mistaken) ConformanceScenario.Passes else scenario)
        }
    }

    companion object {
        /** The name of the [Fault] the executor has. */
        const val FAULT_PROPERTY = "maestro.conformance.fault"

        /** Optional. The name of a scenario for which the harness wrongly supplies the flow that passes. */
        const val MISTAKEN_SCENARIO_PROPERTY = "maestro.conformance.mistakenScenario"
    }
}
