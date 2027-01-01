package maestro.flowexecutor.conformance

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

        assertThat(run.failures.keys).containsExactlyElementsIn(testsThatMustFail.getValue(fault))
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

    /**
     * The tests that fail for each fault, by name. A fault that is not here fails its case, so adding a fault
     * means deciding what it must break.
     */
    private val testsThatMustFail: Map<Fault, Set<String>> = mapOf(
        // The screenshot test fails too: it needs a step of the failing command that finishes Failed, and the
        // step that fails never finishes. Neither does the step that is cancelled, which the cancelled-step test
        // asks for.
        // In the flow that fails inside its second command, the inner step never finishes either: it is not Failed, and its
        // parent finishes while it is still open.
        Fault.DropsStepFinished to setOf(
            "steps pair up",
            SCREENSHOT,
            CANCELLED_STEP,
            INSIDE_FAILURE,
            "a parent is a step that is still open",
        ),
        // Two parent tests fail too. When every step has the same id, a step inside a loop that finishes also
        // closes the id its parent has, and the parent a step names is looked up as the last step with that id,
        // which is the step before it. The loop test passes: the loop's one step and the parent each step inside
        // names have the same id.
        // The three outcome tests of the newer scenarios fail too: a step's outcome is looked up by its id, and with
        // one id for every step that finds the first step's.
        Fault.RepeatsStepIds to setOf(
            WARNED,
            RETRY_OUTCOMES,
            INSIDE_FAILURE,
            "step ids increase",
            "steps pair up",
            "a parent is a step that is still open",
            PARENT_FROM_ID,
        ),
        Fault.SkipsFlowFinishedWhenInvalid to setOf("flow finished always fires", "a flow that does not load still finishes"),
        Fault.SkipsFlowFinishedOnCancel to setOf("flow finished always fires", "flow finished fires after a cancel"),
        Fault.ListenerThrowDecidesVerdict to setOf("a throwing listener does not change the verdict"),
        // Two more tests fail than the one for the rule. The listener rule's test executes the flow whose
        // second step fails with a throwing listener and requires that execute does not throw. This executor
        // throws for that flow whoever is listening, and the test cannot tell whose fault a throw is. And
        // FlowFinished must carry the result execute returns, which cannot be checked when execute returns
        // none. No other test fails: each takes the verdict from FlowFinished when execute throws, and
        // FlowFinished still fires here. The same goes for the two faults below that throw after FlowFinished.
        Fault.ThrowsOnFailure to setOf(
            "execute returns a result unless it is cancelled",
            "a throwing listener does not change the verdict",
            "flow finished always fires",
        ),
        Fault.SwallowsCancellation to setOf("execute rethrows a cancellation"),
        // Three parent tests fail too. They find the steps of the loop and of the commands that run a subflow
        // by command id, and no step carries those ids. The ids steps do carry are not command ids at all. The
        // screenshot test fails for the same reason: it finds the failing command's steps by command id. So does
        // the one-step test: no command has a step with its id.
        // The tests that find the warned step, the retry and the failing pair by command id fail the same way.
        Fault.CountsCommandIds to setOf(
            WARNED,
            WARNED_SCREENSHOT,
            RETRY_STEPS,
            INSIDE_FAILURE,
            ONE_STEP,
            SCREENSHOT,
            "command ids match between readFlow and execute",
            "a loop gives one step per pass with the command's id",
            "a subflow used twice gives two sets of command ids",
            LOOP_PARENT,
            SUBFLOW_PARENT,
            PARENT_FROM_ID,
        ),
        // Two parent tests fail too: the two uses share ids, so the steps found for one use include the
        // other's, which have the other use's parent, and the shared ids are not command ids. The one-step test
        // fails too: a shared id has a step for each use.
        Fault.SharesSubflowIds to setOf(
            ONE_STEP,
            "a subflow used twice gives two sets of command ids",
            "command ids match between readFlow and execute",
            SUBFLOW_PARENT,
            PARENT_FROM_ID,
        ),
        // The cancelled step's StepFinished is one of the events that are lost.
        Fault.DropsEventsWhenCancelled to setOf(
            CANCELLED_STEP,
            "steps pair up",
            "flow finished always fires",
            "flow finished fires after a cancel",
        ),
        Fault.ThrowsAfterPassing to setOf(
            "execute returns a result unless it is cancelled",
            "flow finished always fires",
            "a throwing listener does not change the verdict",
        ),
        // Two parent tests fail too: the two commands that run the subflow carry each other's ids, so the step
        // found for one use is the parent of the other use's steps. The screenshot test fails too: the step that
        // carries the failing command's id is its neighbour's, which passes. The one-step test fails too: in the
        // flow that ends at its second command, no step carries the first command's id.
        // The warned step's tests and the inner failure's fail too: the second command's id is on its neighbour's step.
        Fault.PermutesCommandIds to setOf(
            WARNED,
            WARNED_SCREENSHOT,
            CARRIES_ON,
            INSIDE_FAILURE,
            ONE_STEP,
            "command ids match between readFlow and execute",
            SUBFLOW_PARENT,
            PARENT_FROM_ID,
            SCREENSHOT,
        ),
        Fault.ReportsTopLevelFile to setOf("command ids match between readFlow and execute"),
        Fault.SendsFlowFinishedTwice to setOf("flow finished always fires", "a flow that does not load still finishes"),
        Fault.ReturnsDifferentResult to setOf("flow finished always fires"),
        Fault.CancelReportsFailed to setOf("flow finished fires after a cancel"),
        Fault.StartsInvalidFlow to setOf("a flow that does not load still finishes"),
        Fault.ThrowsWhenInvalid to setOf("execute returns a result unless it is cancelled", "flow finished always fires"),
        Fault.ListenerThrowEscapes to setOf("a throwing listener does not change the verdict"),
        Fault.UnstableReadFlowIds to setOf("command ids match between readFlow and execute"),
        Fault.DecreasingStepIds to setOf("step ids increase"),
        Fault.StepIdsStartAtOne to setOf("step ids increase"),
        Fault.SkipsAStepId to setOf("step ids increase"),
        // A parent test fails too: a step inside a subflow carries an id under the true place of the command that
        // runs the subflow, and that command's step carries its neighbour's id. The screenshot test fails too: it
        // looks for the second command by the id the contract gives it, and the failing step carries the third's.
        // The one-step test fails for the same reason: no step carries the id the contract gives the first command.
        // The warned step's tests fail too: they look for the second and third commands by the ids the contract gives them.
        Fault.SwapsCommandInfoIds to setOf(
            "command ids match between readFlow and execute",
            PARENT_FROM_ID,
            SCREENSHOT,
            ONE_STEP,
            WARNED,
            WARNED_SCREENSHOT,
            CARRIES_ON,
        ),
        // The retry test and the inner failure test check the parent of the steps inside, and fail too.
        Fault.NestedStepsHaveNoParent to setOf(
            LOOP_PARENT,
            SUBFLOW_PARENT,
            PARENT_FROM_ID,
            RETRY_STEPS,
            INSIDE_FAILURE,
        ),
        // The retry and the command that holds the failure have no step either.
        Fault.ContainersHaveNoStep to setOf(
            ONE_STEP,
            LOOP_PARENT,
            SUBFLOW_PARENT,
            PARENT_FROM_ID,
            RETRY_STEPS,
            INSIDE_FAILURE,
        ),
        // The retry test and the inner failure test check the parent of the steps inside, and fail too.
        Fault.ParentNotYetStarted to setOf(
            LOOP_PARENT,
            SUBFLOW_PARENT,
            "a parent is a step that is still open",
            PARENT_FROM_ID,
            RETRY_STEPS,
            INSIDE_FAILURE,
        ),
        Fault.ParentAlreadyFinished to setOf("a top-level step has no parent", "a parent is a step that is still open", PARENT_FROM_ID),
        Fault.ParentIsOutermostOpenStep to setOf(PARENT_FROM_ID),
        // The loop command has four steps where it executes once, a pass's step names a parent though its command
        // is top-level, and the loop has more than the one step the loop test asks for. The subflow test fails too:
        // the scripted subflow holds a loop, and its passes' steps name the loop's step as their parent, not the
        // step of the command that runs the subflow.
        Fault.LoopHasAStepPerPass to setOf(ONE_STEP, PARENT_FROM_ID, LOOP_PARENT, SUBFLOW_PARENT),
        // The inner failure test fails too: the step that holds the failed step finishes before it.
        Fault.ParentFinishesBeforeChild to setOf(
            "a parent is a step that is still open",
            INSIDE_FAILURE,
        ),
        // The artifact test fails too: the log is listed, and it was not announced before FlowFinished.
        Fault.SendsEventAfterFlowFinished to setOf("flow finished always fires", "flow finished fires after a cancel", ANNOUNCED),
        Fault.InvalidFlowHasNoDiagnostics to setOf("a flow that does not load still finishes"),
        Fault.InvalidFlowHasWrongFailure to setOf("a flow that does not load still finishes"),
        Fault.WritesNoManifest to setOf(MANIFEST),
        Fault.SkipsManifestOnCancel to setOf(MANIFEST),
        Fault.SkipsManifestWhenInvalid to setOf(MANIFEST),
        Fault.ManifestFileDiffersFromResult to setOf(MANIFEST),
        Fault.WritesAnUnlistedFile to setOf(LISTED),
        Fault.ListsAFileThatDoesNotExist to setOf(LISTED),
        Fault.WritesAnUncountedFile to setOf(LISTED),
        Fault.WritesIntoTheWorkspace to setOf(WORKSPACE),
        Fault.ChangesAWorkspaceFile to setOf(WORKSPACE),
        Fault.DoesNotAnnounceTheLog to setOf(ANNOUNCED),
        Fault.AnnouncesTheLogTwice to setOf(ANNOUNCED),
        Fault.AlsoAnnouncesAnAbsolutePath to setOf(ANNOUNCED),
        // Two tests fail, and both should: the screenshot is a file under a listed folder that nobody announced,
        // and the failed step has no ArtifactWritten of its own.
        // The same goes for the warned step, the failed attempt and the step that fails inside another command.
        Fault.DoesNotAnnounceTheScreenshot to setOf(
            ANNOUNCED,
            SCREENSHOT,
            WARNED_SCREENSHOT,
            RETRY_SCREENSHOT,
            INSIDE_SCREENSHOT,
        ),
        // Every step that fails by itself has no screenshot: the warned one, the failed attempt and the inner one too.
        Fault.TakesNoFailureScreenshot to setOf(
            SCREENSHOT,
            WARNED_SCREENSHOT,
            RETRY_SCREENSHOT,
            INSIDE_SCREENSHOT,
        ),
        // Every such screenshot has no step: the warned step's, the failed attempt's and the inner step's too.
        Fault.FailureScreenshotHasNoStep to setOf(
            SCREENSHOT,
            WARNED_SCREENSHOT,
            RETRY_SCREENSHOT,
            INSIDE_SCREENSHOT,
        ),
        // The failing command has two steps where it executes once, and the inner one names a parent though its
        // command is top-level. The screenshot test fails too: it reads the command's one step, and there are two.
        Fault.FailingCommandHasTwoSteps to setOf(ONE_STEP, PARENT_FROM_ID, SCREENSHOT),
        Fault.ListsAPathAboveTheOutputDirectory to setOf(LISTED),
        Fault.ListsAnAbsolutePath to setOf(LISTED),
        Fault.ListsALinkToOutside to setOf(LISTED),
        Fault.ManifestIsALinkToOutside to setOf(LISTED),
        Fault.FolderEntryIsALinkToOutside to setOf(LISTED),
        Fault.LinksAnUnlistedFolder to setOf(LISTED),
        Fault.AnnouncesAStepThatNeverStarted to setOf(ANNOUNCEMENT),
        Fault.AnnouncesTheLogAsARecording to setOf(ANNOUNCEMENT),
        // The screenshot test passes, as it must: the failed step has an ArtifactWritten of kind SCREENSHOT. What
        // gives the fault away is that the file it names is listed as the log.
        Fault.AnnouncesTheLogAsTheScreenshot to setOf(ANNOUNCEMENT),
        // It goes on after a failure inside a command as well.
        Fault.ContinuesAfterFailure to setOf(
            STOPS_AFTER_FAILURE,
            INSIDE_STOPS,
        ),
        Fault.FailedResultHasNoFailure to setOf(FAILED_FLOW),
        Fault.CancelledStepReportsPassed to setOf(CANCELLED_STEP),
        Fault.StartsStepsAfterCancel to setOf(NO_STEP_AFTER_CANCEL),
        Fault.WritesManifestAfterFlowFinished to setOf(MANIFEST),
        // The five older tests that read the flow fail. The flow that must not load is not among them.
        // So do the retry's three tests and the inner failure test, which find their commands in what readFlow gives.
        Fault.ReadFlowRejectsEveryFlow to setOf(
            RETRY_STEPS,
            RETRY_OUTCOMES,
            RETRY_SCREENSHOT,
            INSIDE_FAILURE,
            ONE_STEP,
            "command ids match between readFlow and execute",
            "a subflow used twice gives two sets of command ids",
            LOOP_PARENT,
            SUBFLOW_PARENT,
        ),
        Fault.ReportsFailedStepAsPassed to setOf(SCREENSHOT),
        Fault.ReportsFailedStepAsWarned to setOf(SCREENSHOT),
        Fault.ReportsFailedStepAsCancelled to setOf(SCREENSHOT),
        // Nothing fails, and nothing should. The retry passes, so the step that failed in its first attempt does
        // not end the flow, and the second command still executes. This is also what pins that a step may finish
        // Failed in a flow that goes on.
        Fault.FirstCommandRetries to emptySet(),
        Fault.TopLevelPassHasTwoSteps to setOf(ONE_STEP),
        Fault.WarnedStepReportsFailed to setOf(WARNED),
        Fault.WarnedStepReportsPassed to setOf(WARNED),
        // The one-step test fails too: the third command executes once in that flow, and has no step.
        Fault.StopsAfterAWarnedStep to setOf(CARRIES_ON, ONE_STEP),
        Fault.WarnedStepFailsTheFlow to setOf(CARRIED_ON_VERDICT),
        Fault.TakesNoScreenshotForAWarnedStep to setOf(WARNED_SCREENSHOT),
        Fault.FailedAttemptReportsWarned to setOf(RETRY_OUTCOMES),
        Fault.FailedAttemptReportsPassed to setOf(RETRY_OUTCOMES),
        // The outcome and screenshot tests have nothing to read when the command inside has one step, and say nothing.
        Fault.SkipsTheFailedAttemptsStep to setOf(RETRY_STEPS),
        Fault.RetryStepReportsFailed to setOf(RETRY_OUTCOMES),
        // The retry has three steps where it executes once, and an attempt's step names a parent though its
        // command is top-level.
        Fault.RetryHasAStepPerAttempt to setOf(RETRY_STEPS, ONE_STEP, PARENT_FROM_ID),
        Fault.ContainerReportsPassed to setOf(INSIDE_FAILURE),
        Fault.ContainerReportsWarned to setOf(INSIDE_FAILURE),
        Fault.ContainerCarriesAnotherFailure to setOf(INSIDE_FAILURE),
        Fault.WarnedStepHasNoFailureField to setOf(FAILURE_FIELD),
        Fault.FailedStepHasNoFailureField to setOf(FAILURE_FIELD),
        Fault.PassedStepCarriesAFailure to setOf(FAILURE_FIELD),
        // Nothing fails, and nothing should. A command that is skipped has one step, which finishes Skipped.
        Fault.ACommandIsSkipped to emptySet(),
    )

    @Test
    fun `a failing command that holds other commands is reported as the scenario's`() {
        val run = runSuite(Fault.None, otherFlow = ConformanceScenario.SecondStepFails to "pass\nloop 1 fail\npass\n")

        assertThat(run.failures.keys).containsExactly(SCREENSHOT, STOPS_AFTER_FAILURE)
        for ((test, message) in run.failures) {
            assertWithMessage("The failure message of \"$test\"").that(message)
                .startsWith("Scenario `SecondStepFails`: the second command of the harness's flow must hold no other commands")
        }
    }

    @Test
    fun `a retry whose command passes at once is reported as the scenario's`() {
        val run = runSuite(Fault.None, otherFlow = ConformanceScenario.RetryPassesAtSecondAttempt to "retry pass\n")

        assertThat(run.failures.keys).containsExactly(RETRY_STEPS)
        assertThat(run.failures.getValue(RETRY_STEPS)).startsWith(
            "Scenario `RetryPassesAtSecondAttempt`: the command inside the retry of the harness's flow must fail at its first attempt " +
                "and pass at its second",
        )
    }

    @Test
    fun `a carry-on flow without exactly three commands is reported as the scenario's`() {
        val run = runSuite(Fault.None, otherFlow = ConformanceScenario.CarriesOnAfterAFailure to "pass\nwarn\n")

        assertThat(run.failures.keys).containsExactly(WARNED, WARNED_SCREENSHOT, CARRIES_ON, CARRIED_ON_VERDICT)
        for ((test, message) in run.failures) {
            assertWithMessage("The failure message of \"$test\"").that(message)
                .startsWith("Scenario `CarriesOnAfterAFailure`: the harness's flow must have exactly three top-level commands")
        }
    }

    @Test
    fun `a carry-on flow whose third command is skipped is reported as the scenario's`() {
        val run = runSuite(Fault.None, otherFlow = ConformanceScenario.CarriesOnAfterAFailure to "pass\nwarn\nskip\n")

        assertThat(run.failures.keys).containsExactly(WARNED, WARNED_SCREENSHOT, CARRIES_ON, CARRIED_ON_VERDICT)
        for ((test, message) in run.failures) {
            assertWithMessage("The failure message of \"$test\"").that(message)
                .startsWith("Scenario `CarriesOnAfterAFailure`: the third command of the harness's flow must execute and pass")
        }
    }

    @Test
    fun `a readFlow that throws for a flow that must load is reported with its diagnostics`() {
        val run = runSuite(Fault.ReadFlowRejectsEveryFlow)

        assertThat(run.failures).isNotEmpty()
        for ((test, message) in run.failures) {
            assertWithMessage("The failure message of \"$test\"").that(message).contains("readFlow threw InvalidFlowException")
            assertWithMessage("The failure message of \"$test\"").that(message).contains("flow.script:1: ${ScriptedFlowExecutor.REFUSAL}")
        }
    }

    @Test
    fun `a cancel scenario that ends by itself is reported as the scenario's, with what execute threw`() {
        val cancelTest = "execute rethrows a cancellation"

        val returned = runSuite(Fault.None, mistakenScenario = ConformanceScenario.WaitsUntilCancelled)
        assertThat(returned.failures[cancelTest]).startsWith(
            "Scenario `WaitsUntilCancelled`: the harness's flow must wait in its first step until the suite cancels it, " +
                "but the execution ended by itself with the verdict Failed",
        )

        val threw = runSuite(Fault.ThrowsWhenInvalid, mistakenScenario = ConformanceScenario.WaitsUntilCancelled)
        assertThat(threw.failures[cancelTest]).startsWith(
            "Scenario `WaitsUntilCancelled`: the execution ended before the suite cancelled it, " +
                "because execute threw maestro.flowexecutor.contract.InvalidFlowException",
        )
    }

    private companion object {
        /** The number of rule tests in the suite when this proof was written. */
        const val RULE_TESTS = 38

        const val FAILURE_FIELD = "a step's failure field agrees with its outcome"
        const val WARNED = "a step whose command was told to carry on finishes Warned"
        const val WARNED_SCREENSHOT = "a warned step has a screenshot"
        const val CARRIES_ON = "the flow carries on after a warned step"
        const val CARRIED_ON_VERDICT = "a flow that carried on after a failure passes"
        const val RETRY_STEPS = "a retry has one step, and its command a step for each attempt"
        const val RETRY_OUTCOMES = "a failed attempt is Failed and the retry passes"
        const val RETRY_SCREENSHOT = "a failed attempt has a screenshot"
        const val INSIDE_FAILURE = "a step that holds a failed step fails with its failure"
        const val INSIDE_SCREENSHOT = "a step that fails inside another command has a screenshot"
        const val INSIDE_STOPS = "a failure inside a command stops the commands after it"
        const val ONE_STEP = "a command that executes once has one step"
        const val PARENT_FROM_ID = "a step's parent is a step of the command its command is inside"
        const val LOOP_PARENT = "a loop has a step, which is the parent of the steps inside it"
        const val STOPS_AFTER_FAILURE = "a failure stops the commands after it"
        const val FAILED_FLOW = "a failed flow carries the failure that decided it"
        const val CANCELLED_STEP = "a step that is open when the flow is cancelled finishes as cancelled"
        const val NO_STEP_AFTER_CANCEL = "no step starts after a cancel"
        const val ANNOUNCEMENT = "an announcement names a step that started and the kind of its entry"
        const val ANNOUNCED = "every listed file is announced once before FlowFinished"
        const val SCREENSHOT = "a failed step has a screenshot"
        const val LISTED = "every file in the output directory is listed and every listed file exists"
        const val WORKSPACE = "the workspace is unchanged"
        const val MANIFEST = "the manifest is written and is the result's artifacts"
        const val SUBFLOW_PARENT = "a command that runs a subflow has a step, which is the parent of the subflow's steps"
    }

    /** The outcome of running [FaultyExecutorConformanceSuite]: the tests that ran, and the failed ones' messages. */
    private class SuiteRun(val tests: List<String>, val failures: Map<String, String>)

    private fun runSuite(
        fault: Fault,
        mistakenScenario: ConformanceScenario? = null,
        otherFlow: Pair<ConformanceScenario, String>? = null,
    ): SuiteRun {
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
        otherFlow?.let { (scenario, script) ->
            System.setProperty(FaultyExecutorConformanceSuite.OTHER_FLOW_SCENARIO_PROPERTY, scenario.name)
            System.setProperty(FaultyExecutorConformanceSuite.OTHER_FLOW_PROPERTY, script)
        }
        try {
            LauncherFactory.create().execute(request, listener)
        } finally {
            System.clearProperty(FaultyExecutorConformanceSuite.FAULT_PROPERTY)
            System.clearProperty(FaultyExecutorConformanceSuite.MISTAKEN_SCENARIO_PROPERTY)
            System.clearProperty(FaultyExecutorConformanceSuite.OTHER_FLOW_SCENARIO_PROPERTY)
            System.clearProperty(FaultyExecutorConformanceSuite.OTHER_FLOW_PROPERTY)
        }
        assertWithMessage("The launcher ran no tests for $fault").that(tests).isNotEmpty()
        return SuiteRun(tests, failures)
    }
}
