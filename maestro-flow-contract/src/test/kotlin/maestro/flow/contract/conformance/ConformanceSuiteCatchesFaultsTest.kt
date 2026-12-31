package maestro.flow.contract.conformance

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.launcher.TestExecutionListener
import org.junit.platform.launcher.TestIdentifier
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder
import org.junit.platform.launcher.core.LauncherFactory

/**
 * Proves the conformance suite: it passes an executor that follows the contract, and for each way of breaking
 * the contract it fails the tests for the broken rule and no others.
 */
class ConformanceSuiteCatchesFaultsTest {

    @ParameterizedTest
    @EnumSource(value = Fault::class, names = ["None"], mode = EnumSource.Mode.EXCLUDE)
    fun `the suite fails the tests for the rule a fault breaks, and only those`(fault: Fault) {
        val run = runSuite(fault)

        assertThat(run.failures.keys).containsExactlyElementsIn(testsThatMustFail(fault))
    }

    @Test
    fun `the suite passes an executor that follows the contract`() {
        val run = runSuite(Fault.None)

        assertThat(run.failures).isEmpty()
        assertThat(run.tests.size).isAtLeast(RULE_TESTS)
    }

    @Test
    fun `a harness flow that does not do what its scenario asks is reported as the scenario's`() {
        val run = runSuite(Fault.None, mistakenScenario = ConformanceScenario.SecondStepFails)

        assertThat(run.failures).isNotEmpty()
        for ((test, message) in run.failures) {
            assertWithMessage("The failure message of \"$test\"").that(message)
                .startsWith("Scenario `SecondStepFails`: the harness's flow must fail at its second step")
        }
    }

    private fun testsThatMustFail(fault: Fault): Set<String> = when (fault) {
        Fault.None -> emptySet()
        Fault.DropsStepFinished -> setOf("steps pair up")
        Fault.RepeatsStepIds -> setOf("step ids increase", "steps pair up")
        Fault.SkipsFlowFinishedWhenInvalid -> setOf("flow finished always fires", "a flow that does not load still finishes")
        Fault.SkipsFlowFinishedOnCancel -> setOf("flow finished always fires", "flow finished fires after a cancel")
        Fault.ListenerThrowDecidesVerdict -> setOf("a throwing listener does not change the verdict")
        // The listener rule's test fails too. It executes the flow whose second step fails with a throwing
        // listener and requires that execute does not throw. This executor throws for that flow whoever is
        // listening, and the test cannot tell whose fault a throw is. No other test fails: each takes the
        // verdict from FlowFinished when execute throws, and FlowFinished still fires here.
        Fault.ThrowsOnFailure -> setOf(
            "execute returns a result for a failed execution",
            "a throwing listener does not change the verdict",
        )
        Fault.SwallowsCancellation -> setOf("execute rethrows a cancellation")
        Fault.CountsCommandIds -> setOf(
            "command ids match between readFlow and execute",
            "a loop gives one step per pass with the command's id",
            "a subflow used twice gives two sets of command ids",
        )
        Fault.SharesSubflowIds -> setOf(
            "a subflow used twice gives two sets of command ids",
            "command ids match between readFlow and execute",
        )
    }

    private companion object {
        /** The number of rule tests in the suite when this proof was written. */
        const val RULE_TESTS = 11
    }

    /** The outcome of running [FaultyExecutorConformanceSuite]: the tests that ran, and the failed ones' messages. */
    private class SuiteRun(val tests: List<String>, val failures: Map<String, String>)

    private fun runSuite(fault: Fault, mistakenScenario: ConformanceScenario? = null): SuiteRun {
        val tests = mutableListOf<String>()
        val failures = mutableMapOf<String, String>()
        val listener = object : TestExecutionListener {
            override fun executionFinished(testIdentifier: TestIdentifier, testExecutionResult: TestExecutionResult) {
                if (!testIdentifier.isTest) return
                val name = (testIdentifier.source.orElse(null) as? MethodSource)?.methodName ?: testIdentifier.displayName
                tests += name
                if (testExecutionResult.status != TestExecutionResult.Status.SUCCESSFUL) {
                    failures[name] = testExecutionResult.throwable.map { it.message.orEmpty() }.orElse("")
                }
            }
        }
        val request = LauncherDiscoveryRequestBuilder.request()
            .selectors(selectClass(FaultyExecutorConformanceSuite::class.java))
            .build()

        System.setProperty(FaultyExecutorConformanceSuite.FAULT_PROPERTY, fault.name)
        mistakenScenario?.let { System.setProperty(FaultyExecutorConformanceSuite.MISTAKEN_SCENARIO_PROPERTY, it.name) }
        try {
            LauncherFactory.create().execute(request, listener)
        } finally {
            System.clearProperty(FaultyExecutorConformanceSuite.FAULT_PROPERTY)
            System.clearProperty(FaultyExecutorConformanceSuite.MISTAKEN_SCENARIO_PROPERTY)
        }
        assertWithMessage("The launcher ran no tests for $fault").that(tests).isNotEmpty()
        return SuiteRun(tests, failures)
    }
}
