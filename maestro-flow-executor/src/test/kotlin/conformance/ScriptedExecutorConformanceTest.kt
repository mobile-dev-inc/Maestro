package maestro.flowexecutor.conformance

/** Runs the conformance suite against the scripted executor as it is meant to be: following the contract. */
class ScriptedExecutorConformanceTest : FlowExecutorConformanceTest<FakeDevice>() {
    override fun harness(): ConformanceHarness<FakeDevice> = ScriptedHarness(Fault.None)
}

/** The scripted executor's flow for each scenario, in its line-based script. */
class ScriptedHarness(private val fault: Fault) : ConformanceHarness<FakeDevice> {

    override val executor = ScriptedFlowExecutor(fault)

    override fun device() = FakeDevice()

    override fun flow(scenario: ConformanceScenario): ScenarioFlow = when (scenario) {
        // A command may be skipped, as long as it has its one step.
        ConformanceScenario.Passes -> single(if (fault == Fault.ACommandIsSkipped) "pass\nskip\npass\n" else "pass\npass\n")
        // The first command may be a retry whose first attempt fails, as long as the retry passes.
        ConformanceScenario.SecondStepFails -> single(if (fault == Fault.FirstCommandRetries) "retry flaky\nfail\npass\n" else "pass\nfail\npass\n")
        ConformanceScenario.LoopOfThreePasses -> single("loop 3 pass\n")
        ConformanceScenario.SubflowUsedTwice -> ScenarioFlow(
            files = mapOf(
                "flow.script" to "run shared/sub.script\nrun shared/sub.script\n",
                "shared/sub.script" to "pass\nloop 2 pass\n",
            ),
            main = "flow.script",
        )
        ConformanceScenario.WaitsUntilCancelled -> single("wait\npass\n")
        ConformanceScenario.DoesNotLoad -> single("pass\nexplode\n")
        ConformanceScenario.CarriesOnAfterAFailure -> single("pass\nwarn\npass\n")
        ConformanceScenario.RetryPassesAtSecondAttempt -> single("retry flaky\n")
        ConformanceScenario.FailsInsideACommand -> single("pass\nloop 1 fail\npass\n")
    }

    private fun single(text: String) = ScenarioFlow(files = mapOf("flow.script" to text), main = "flow.script")
}
