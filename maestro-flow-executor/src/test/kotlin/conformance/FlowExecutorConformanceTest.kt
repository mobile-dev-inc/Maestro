package maestro.flowexecutor.conformance

import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.commandAt
import maestro.utils.artifacts.ArtifactKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The rules every flow executor follows, as tests. An executor runs the suite against itself by subclassing
 * this class and supplying a [ConformanceHarness].
 *
 * The suite executes the harness's flow for each [ConformanceScenario] and asserts only on the events the
 * executor sends, the results it returns, what `readFlow` says, what the execution left in its output
 * directory, and whether the workspace is as it was. It never reads flow text or the device.
 *
 * Before a rule is checked, the suite checks that the scenario's flow did what the scenario asks. A flow
 * that does not is reported as a failure that starts with the scenario's name, so a mistake in a harness is
 * not mistaken for a broken rule.
 */
abstract class FlowExecutorConformanceTest<Device> {

    /**
     * The executor under test and its flows.
     *
     * The suite calls this once for each test instance, which with JUnit's default lifecycle is once per test.
     * It then uses that one harness for everything the test does: several executions and `readFlow` calls,
     * one after another and never two at once. So the executor has to work more than once, and each
     * execution gets its own device from [ConformanceHarness.device].
     */
    protected abstract fun harness(): ConformanceHarness<Device>

    private val harness: ConformanceHarness<Device> by lazy { harness() }

    @field:TempDir
    protected lateinit var tempDir: Path

    private var executionCount = 0

    @Test
    fun `steps pair up`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            val started = mutableSetOf<Int>()
            val finished = mutableSetOf<Int>()
            for (event in execution.events) {
                if (event is StepStarted) {
                    assertWithMessage("${execution.scenario}: step id ${event.stepId} starts twice")
                        .that(started.add(event.stepId)).isTrue()
                }
                if (event is StepFinished) {
                    assertWithMessage("${execution.scenario}: StepFinished for ${event.stepId} has no earlier StepStarted")
                        .that(started).contains(event.stepId)
                    assertWithMessage("${execution.scenario}: step id ${event.stepId} finishes twice")
                        .that(finished.add(event.stepId)).isTrue()
                }
            }
            assertWithMessage("${execution.scenario}: the steps that finished are not the steps that started")
                .that(finished).containsExactlyElementsIn(started)
        }
    }

    @Test
    fun `a step's failure field agrees with its outcome`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            val disagree = execution.events.filterIsInstance<StepFinished>().filter { finished ->
                val expected = when (val outcome = finished.outcome) {
                    is StepOutcome.Failed -> outcome.failure
                    is StepOutcome.Warned -> outcome.failure
                    is StepOutcome.Passed, is StepOutcome.Skipped -> null
                }
                finished.failure != expected
            }
            assertWithMessage(
                "${execution.scenario}: the StepFinished events whose failure field is not what the outcome says. " +
                    "It equals the outcome's failure for Failed and Warned, and is null for Passed and Skipped",
            ).that(disagree.map { "step ${it.stepId}: outcome ${it.outcome}, failure ${it.failure}" }).isEmpty()
        }
    }

    @Test
    fun `step ids increase`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            val ids = execution.stepsStarted.map { it.stepId }
            assertWithMessage("${execution.scenario}: the step ids, in the order the steps started. They must be 0, 1, 2 and so on")
                .that(ids).containsExactlyElementsIn(ids.indices).inOrder()
        }
    }

    @Test
    fun `flow finished always fires`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            assertWithMessage("${execution.scenario}: the number of FlowFinished events")
                .that(execution.flowsFinished).hasSize(1)
            assertWithMessage("${execution.scenario}: the last event")
                .that(execution.events.last()).isInstanceOf(FlowFinished::class.java)
            if (execution.scenario != ConformanceScenario.WaitsUntilCancelled) {
                assertWithMessage(
                    "${execution.scenario}: what execute threw. FlowFinished must carry the result execute returns, " +
                        "and execute returned none",
                ).that(execution.thrown).isNull()
            }
            if (execution.result != null) {
                assertWithMessage("${execution.scenario}: the result FlowFinished carries, against the one execute returned")
                    .that(execution.flowsFinished.single().result).isEqualTo(execution.result)
            }
        }
    }

    @Test
    fun `flow finished fires after a cancel`() {
        val execution = execute(ConformanceScenario.WaitsUntilCancelled)

        val last = execution.events.lastOrNull()
        assertWithMessage("The last event of a cancelled execution").that(last).isInstanceOf(FlowFinished::class.java)
        val result = (last as FlowFinished).result
        assertWithMessage("The verdict FlowFinished carries after a cancel").that(result.verdict).isEqualTo(Verdict.Cancelled)
        assertWithMessage("The failure FlowFinished carries after a cancel").that(result.failure).isInstanceOf(Cancelled::class.java)
    }

    @Test
    fun `a flow that does not load still finishes`() {
        val execution = execute(ConformanceScenario.DoesNotLoad)

        assertWithMessage("FlowStarted events for a flow that does not load")
            .that(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertWithMessage("The number of FlowFinished events for a flow that does not load")
            .that(execution.flowsFinished).hasSize(1)
        val result = execution.flowsFinished.single().result
        assertWithMessage("The verdict of a flow that does not load").that(result.verdict).isEqualTo(Verdict.Failed)
        assertWithMessage("The failure of a flow that does not load").that(result.failure).isInstanceOf(FlowInvalid::class.java)
        assertWithMessage("The diagnostics of a flow that does not load")
            .that((result.failure as FlowInvalid).diagnostics).isNotEmpty()
    }

    @Test
    fun `a throwing listener does not change the verdict`() {
        for (scenario in listOf(ConformanceScenario.Passes, ConformanceScenario.SecondStepFails)) {
            val undisturbed = execute(scenario)
            val disturbed = run(scenario, withThrowingListener = true)

            assertWithMessage("$scenario: what execute threw when a listener throws from every method")
                .that(disturbed.thrown).isNull()
            assertWithMessage("$scenario: the verdict when a listener throws from every method")
                .that(disturbed.result?.verdict).isEqualTo(undisturbed.verdict)
        }
    }

    @Test
    fun `execute returns a result unless it is cancelled`() {
        val scenarios = ConformanceScenario.entries - ConformanceScenario.WaitsUntilCancelled
        for (execution in scenarios.map { execute(it) }) {
            assertWithMessage("${execution.scenario}: what execute threw for an execution that was not cancelled")
                .that(execution.thrown).isNull()
            assertWithMessage("${execution.scenario}: the result execute returned").that(execution.result).isNotNull()
        }
    }

    @Test
    fun `execute rethrows a cancellation`() {
        val execution = execute(ConformanceScenario.WaitsUntilCancelled)

        assertWithMessage("What execute returned after it was cancelled. It must rethrow the cancellation instead")
            .that(execution.result).isNull()
        assertWithMessage("What execute threw after it was cancelled")
            .that(execution.thrown).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun `command ids match between readFlow and execute`() {
        val scenarios = listOf(
            ConformanceScenario.Passes,
            ConformanceScenario.SecondStepFails,
            ConformanceScenario.LoopOfThreePasses,
            ConformanceScenario.SubflowUsedTwice,
            ConformanceScenario.CarriesOnAfterAFailure,
            ConformanceScenario.RetryPassesAtSecondAttempt,
            ConformanceScenario.FailsInsideACommand,
        )
        for (execution in scenarios.map { execute(it) }) {
            val scenario = execution.scenario
            val flow = readFlow(execution)
            val commands = commandsIn(flow)

            assertWithMessage("$scenario: the command ids of a second readFlow, against those of the first")
                .that(commandIds(readFlow(execution)))
                .containsExactlyElementsIn(commands.map { it.id }).inOrder()
            for (command in commands) {
                val pointsAt = flow.commandAt(command.id)
                assertWithMessage(
                    "$scenario: readFlow gives the command at ${command.place} the id ${command.id}, " +
                        "which points at ${pointsAt?.let { "the command at ${it.place}" } ?: "no command"}. Whether it points at the command itself",
                ).that(pointsAt === command).isTrue()
            }

            for (step in execution.stepsStarted) {
                val carries = "$scenario: step ${step.stepId} carries the command id ${step.commandId}."
                val command = flow.commandAt(step.commandId)
                    ?: fail("$carries It points at no command in what readFlow gives")
                assertWithMessage("$carries The step's start line, against that command's in readFlow")
                    .that(step.startLine).isEqualTo(command.startLine)
                assertWithMessage("$carries The step's file, against that command's in readFlow")
                    .that(step.file.toAbsolutePath().normalize()).isEqualTo(command.file.toAbsolutePath().normalize())
            }
        }
    }

    @Test
    fun `a loop gives one step per pass with the command's id`() {
        val execution = execute(ConformanceScenario.LoopOfThreePasses)

        val stepsPerCommand = execution.stepsStarted.groupingBy { it.commandId }.eachCount()
        assertWithMessage("${execution.scenario}: the number of steps each command id has. The command inside the loop must have three")
            .that(stepsPerCommand.values).contains(LOOP_PASSES)
    }

    @Test
    fun `a subflow used twice gives two sets of command ids`() {
        val execution = execute(ConformanceScenario.SubflowUsedTwice)

        val scenario = execution.scenario
        val subflows = readFlow(execution).commands.mapNotNull { it.subflow }
        assertWithMessage("$scenario: the number of top-level commands for which readFlow gives a subflow")
            .that(subflows.size).isEqualTo(2)
        val (first, second) = subflows.map { commandIds(it).toSet() }
        assertWithMessage("$scenario: the command ids under the first use of the subflow").that(first).isNotEmpty()
        assertWithMessage("$scenario: the command ids under the second use of the subflow").that(second).isNotEmpty()
        assertWithMessage("$scenario: the command ids the two uses of the subflow share").that(first intersect second).isEmpty()

        val executed = execution.stepsStarted.map { it.commandId }.toSet()
        assertWithMessage("$scenario: the command ids of the steps reported for the first use of the subflow")
            .that(executed intersect first).isNotEmpty()
        assertWithMessage("$scenario: the command ids of the steps reported for the second use of the subflow")
            .that(executed intersect second).isNotEmpty()
    }

    @Test
    fun `a step's parent is a step of the command its command is inside`() {
        val scenarios = ConformanceScenario.entries - ConformanceScenario.DoesNotLoad
        for (execution in scenarios.map { execute(it) }) {
            val earlier = mutableMapOf<Int, StepStarted>()
            for (step in execution.stepsStarted) {
                val holder = CommandIds.parentOf(step.commandId)
                val names = "${execution.scenario}: step ${step.stepId} (${step.commandId}) names step ${step.parentStepId} as its parent."
                if (holder == null) {
                    assertWithMessage("$names Its command is top-level, so it must have no parent").that(step.parentStepId).isNull()
                } else {
                    // A parent that had not started has no command id, and fails this too.
                    assertWithMessage("$names The command id of that parent, which must be the command its command is inside")
                        .that(step.parentStepId?.let { earlier[it] }?.commandId).isEqualTo(holder)
                }
                earlier[step.stepId] = step
            }
        }
    }

    @Test
    fun `a loop has a step, which is the parent of the steps inside it`() {
        val execution = execute(ConformanceScenario.LoopOfThreePasses)

        val scenario = execution.scenario
        val loops = readFlow(execution).commands.filter { it.subcommands.isNotEmpty() }
        assertWithMessage("$scenario: the number of top-level commands for which readFlow gives subcommands")
            .that(loops.size).isEqualTo(1)
        val loop = loops.single()
        val loopStep = onlyStepOf(execution, loop.id, "the loop command")

        val insideIds = loop.subcommands.map { it.id }
        val parents = execution.stepsStarted.filter { it.commandId in insideIds }.map { it.parentStepId }
        assertWithMessage("$scenario: the number of steps of the command inside the loop").that(parents.size).isEqualTo(LOOP_PASSES)
        assertWithMessage("$scenario: the parents of the steps of the command inside the loop. Each must be the loop's step, $loopStep")
            .that(parents.toSet()).containsExactly(loopStep)
    }

    @Test
    fun `a command that runs a subflow has a step, which is the parent of the subflow's steps`() {
        val execution = execute(ConformanceScenario.SubflowUsedTwice)

        val scenario = execution.scenario
        val runners = readFlow(execution).commands.filter { it.subflow != null }
        assertWithMessage("$scenario: the number of top-level commands for which readFlow gives a subflow")
            .that(runners.size).isEqualTo(2)
        for ((use, runner) in runners.withIndex()) {
            val runnerStep = onlyStepOf(execution, runner.id, "the command that runs the subflow, use ${use + 1}")

            val subflow = checkNotNull(runner.subflow)
            val insideIds = (subflow.onFlowStart + subflow.commands + subflow.onFlowComplete).map { it.id }
            val parents = execution.stepsStarted.filter { it.commandId in insideIds }.map { it.parentStepId }
            assertWithMessage("$scenario: the steps of the subflow's own commands, use ${use + 1}").that(parents).isNotEmpty()
            assertWithMessage(
                "$scenario: the parents of the steps of the subflow's own commands, use ${use + 1}. " +
                    "Each must be the step of the command that runs the subflow, $runnerStep",
            ).that(parents.toSet()).containsExactly(runnerStep)
        }
    }

    /**
     * A command has one step each time it executes: no step for a loop's pass or a retry's attempt, and no
     * second step for the same execution of a command. The suite can count where it knows how often a command
     * executes, which is once for every command that is not inside another command. How often a command
     * inside a loop or a retry executes is for the loop tests and the executor's own tests.
     */
    @Test
    fun `a command that executes once has one step`() {
        val passing = listOf(
            ConformanceScenario.Passes,
            ConformanceScenario.LoopOfThreePasses,
            ConformanceScenario.SubflowUsedTwice,
            ConformanceScenario.CarriesOnAfterAFailure,
            ConformanceScenario.RetryPassesAtSecondAttempt,
        )
        for (execution in passing.map { execute(it) }) {
            val stepsPerCommand = execution.stepsStarted.groupingBy { it.commandId }.eachCount()
            val wrong = commandsThatExecuteOnce(readFlow(execution)).filter { stepsPerCommand[it.id] != 1 }
            assertWithMessage(
                "${execution.scenario}: the commands that execute once and do not have exactly one step. " +
                    "They are the flow's commands and hooks, and those of each subflow, but nothing inside a loop or a retry",
            ).that(wrong.map { "${it.id} at ${it.place} has ${stepsPerCommand[it.id] ?: 0} steps" }).isEmpty()
        }

        // These flows end at their second command, so only the first two are known to execute, once each.
        for (failing in listOf(ConformanceScenario.SecondStepFails, ConformanceScenario.FailsInsideACommand).map {
            execute(it)
        }) {
            val stepsPerCommand = failing.stepsStarted.groupingBy { it.commandId }.eachCount()
            for (command in listOf(FIRST_COMMAND, SECOND_COMMAND)) {
                assertWithMessage("${failing.scenario}: the number of steps of $command, which executes once")
                    .that(stepsPerCommand[command] ?: 0).isEqualTo(1)
            }
        }
    }

    @Test
    fun `a top-level step has no parent`() {
        val execution = execute(ConformanceScenario.Passes)

        assertWithMessage("${execution.scenario}: the parents of the steps. Every command is top-level, so each must be null")
            .that(execution.stepsStarted.mapNotNull { it.parentStepId }).isEmpty()
    }

    @Test
    fun `a parent is a step that is still open`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            // The steps that have started and not finished, each with the parent it named.
            val open = mutableMapOf<Int, Int?>()
            for (event in execution.events) {
                if (event is StepStarted) {
                    checkParentIsOpen(execution.scenario, event, open.keys)
                    open[event.stepId] = event.parentStepId
                }
                if (event is StepFinished) {
                    open -= event.stepId
                    checkNoChildIsOpen(execution.scenario, event, open)
                }
            }
        }
    }

    @Test
    fun `the manifest is written and is the result's artifacts`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            assertWithMessage("${execution.scenario}: whether ${Bundle.MANIFEST} is a file in the output directory")
                .that(Files.isRegularFile(execution.outputDir.resolve(Bundle.MANIFEST))).isTrue()
            // With no FlowFinished there is no result to compare with, and that rule's own tests say so.
            val reported = execution.reported ?: continue
            assertWithMessage("${execution.scenario}: what ${Bundle.MANIFEST} says, against the artifacts of the result FlowFinished carries")
                .that(Bundle.readManifest(execution.outputDir)).isEqualTo(reported.artifacts)
            val whenFinished = execution.manifestWhenFlowFinished
            assertWithMessage("${execution.scenario}: whether ${Bundle.MANIFEST} was a file in the output directory when FlowFinished arrived")
                .that(whenFinished != null).isTrue()
            assertWithMessage("${execution.scenario}: whether ${Bundle.MANIFEST} still holds the bytes it held when FlowFinished arrived")
                .that(whenFinished.contentEquals(Files.readAllBytes(execution.outputDir.resolve(Bundle.MANIFEST)))).isTrue()
        }
    }

    @Test
    fun `every file in the output directory is listed and every listed file exists`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            // With no FlowFinished there is no manifest to read, and that rule's own tests say so.
            val manifest = execution.reported?.artifacts ?: continue
            assertWithMessage(
                "${execution.scenario}: the manifest paths that point out of the output directory. " +
                    "A path is relative to it, and no segment is `..`",
            ).that(manifest.entries.map { it.relativePath }.filter { Bundle.leavesItsFolder(it) }).isEmpty()
            assertWithMessage(
                "${execution.scenario}: what is in the output directory but is really somewhere else, such as a symbolic link to a " +
                    "file or a folder outside it. ${Bundle.MANIFEST}, every listed file and every folder must be in the directory itself",
            ).that(Bundle.pathsThatLeave(execution.outputDir)).isEmpty()
            for (entry in manifest.entries) {
                val path = execution.outputDir.resolve(entry.relativePath)
                val count = entry.count
                if (count == null) {
                    assertWithMessage("${execution.scenario}: whether the ${entry.kind} entry's file ${entry.relativePath} exists")
                        .that(Files.isRegularFile(path)).isTrue()
                } else {
                    assertWithMessage("${execution.scenario}: whether the ${entry.kind} entry's folder ${entry.relativePath} exists")
                        .that(Files.isDirectory(path)).isTrue()
                    assertWithMessage("${execution.scenario}: the files in ${entry.relativePath}, which its entry counts as $count")
                        .that(Bundle.filesIn(path)).hasSize(count)
                }
            }
            assertWithMessage("${execution.scenario}: the files the manifest lists, against every file in the output directory but ${Bundle.MANIFEST}")
                .that(Bundle.listedFiles(execution.outputDir, manifest))
                .containsAtLeastElementsIn(Bundle.filesIn(execution.outputDir) - Bundle.MANIFEST)
        }
    }

    @Test
    fun `the workspace is unchanged`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            assertWithMessage("${execution.scenario}: the workspace after the execution, against the workspace before it, each file by its size and a hash")
                .that(execution.workspaceAfter).isEqualTo(execution.workspaceBefore)
        }
    }

    @Test
    fun `every listed file is announced once before FlowFinished`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            // With no FlowFinished there is no manifest to read, and that rule's own tests say so.
            val manifest = execution.reported?.artifacts ?: continue
            val announced = execution.events.takeWhile { it !is FlowFinished }
                .filterIsInstance<ArtifactWritten>().map { it.relativePath }

            // Compared as lists: a listed file with no ArtifactWritten, one with two, and an ArtifactWritten for a
            // path the manifest does not list all fail here. A folder entry lists every file under its folder.
            assertWithMessage("${execution.scenario}: the paths announced by ArtifactWritten before FlowFinished, against the files the manifest lists")
                .that(announced).containsExactlyElementsIn(Bundle.listedFiles(execution.outputDir, manifest))
        }
    }

    @Test
    fun `an announcement names a step that started and the kind of its entry`() {
        for (execution in ConformanceScenario.entries.map { execute(it) }) {
            val announcements = execution.events.filterIsInstance<ArtifactWritten>()
            // The step may start before or after the announcement, and it may have finished.
            val started = execution.stepsStarted.map { it.stepId }.toSet()
            assertWithMessage("${execution.scenario}: the step ids ArtifactWritten events carry that no StepStarted has. The steps that started are $started")
                .that(announcements.mapNotNull { it.stepId }.filterNot { it in started }).isEmpty()

            // With no FlowFinished there is no manifest to read, and that rule's own tests say so.
            val manifest = execution.reported?.artifacts ?: continue
            val wrongKinds = announcements.mapNotNull { announcement ->
                // A path no entry lists is the announcement test's to report.
                val entry = Bundle.entryListing(manifest, announcement.relativePath)
                if (entry == null || entry.kind == announcement.kind) {
                    null
                } else {
                    "${announcement.relativePath} is announced as ${announcement.kind} and listed as ${entry.kind}"
                }
            }
            assertWithMessage("${execution.scenario}: the files whose ArtifactWritten carries another kind than the manifest entry that lists them")
                .that(wrongKinds).isEmpty()
        }
    }

    /**
     * Read in [ConformanceScenario.SecondStepFails] only, and only from the step of its second command, which
     * looks at the screen and holds no other commands. The fake device can give a screenshot, so the executor's
     * capture works and the screenshot must be announced.
     *
     * Nothing is asked of any other command's steps, nor of any other scenario.
     */
    @Test
    fun `a failed step has a screenshot`() {
        val execution = execute(ConformanceScenario.SecondStepFails)
        checkSecondCommandHoldsNothing(execution)

        val scenario = execution.scenario
        val steps = execution.stepsStarted.filter { it.commandId == SECOND_COMMAND }.map { it.stepId }
        assertWithMessage("$scenario: the steps of the second command ($SECOND_COMMAND). It executes once, so it must have exactly one")
            .that(steps).hasSize(1)
        val step = steps.single()
        assertWithMessage("$scenario: whether step $step, the second command's, finishes Failed with a failure that is not a Cancelled")
            .that(failedStepOfFailingCommand(execution)?.stepId).isEqualTo(step)

        val stepsWithScreenshot = execution.events.filterIsInstance<ArtifactWritten>()
            .filter { it.kind == ArtifactKind.SCREENSHOT }.mapNotNull { it.stepId }
        assertWithMessage("$scenario: the steps with an ArtifactWritten of kind SCREENSHOT. Step $step, which failed, must be among them")
            .that(stepsWithScreenshot).contains(step)
    }

    /**
     * Read from the second command's step, once it has finished `Failed`. A step inside the first command may
     * finish `Failed` before that without ending the flow, such as a command inside a retry that passes at its
     * second attempt.
     */
    @Test
    fun `a failure stops the commands after it`() {
        val execution = execute(ConformanceScenario.SecondStepFails)
        checkSecondCommandHoldsNothing(execution)

        // With no failed step of the second command there is nothing to read this from, and the screenshot test says so.
        val failed = failedStepOfFailingCommand(execution) ?: return
        // A hook may still execute after a failure.
        val startedAfter = execution.events.drop(execution.events.indexOf(failed) + 1).filterIsInstance<StepStarted>().filter { step ->
            val inTheCommands = step.commandId.startsWith("/${CommandIds.FlowList.Commands.field}/")
            inTheCommands && step.commandId != SECOND_COMMAND && !step.commandId.startsWith("$SECOND_COMMAND/")
        }
        assertWithMessage(
            "${execution.scenario}: the steps of other commands that started after step ${failed.stepId} ($SECOND_COMMAND) failed. " +
                "Nothing absorbs the failure, so the commands after it must not execute",
        ).that(startedAfter.map { "step ${it.stepId} (${it.commandId})" }).isEmpty()
    }

    @Test
    fun `a failed flow carries the failure that decided it`() {
        checkFailedFlow(execute(ConformanceScenario.SecondStepFails))
        checkFailedFlow(execute(ConformanceScenario.FailsInsideACommand))
    }

    private fun checkFailedFlow(execution: Execution) {
        // With no FlowFinished there is no result to read, and that rule's own tests say so.
        val reported = execution.reported ?: return
        assertWithMessage("${execution.scenario}: the verdict of the result FlowFinished carries").that(reported.verdict).isEqualTo(Verdict.Failed)
        assertWithMessage("${execution.scenario}: the failure of the result FlowFinished carries. A flow that failed says why")
            .that(reported.failure).isNotNull()
        // Where the failure is inside the second command, the flow's failure is the inner step's, as it is.
        val inner = failedStepInsideSecondCommand(execution) ?: return
        assertWithMessage(
            "${execution.scenario}: the failure of the result FlowFinished carries, against the failure of step ${inner.stepId}, " +
                "which failed inside the second command. They must be equal",
        ).that(reported.failure).isEqualTo((inner.outcome as StepOutcome.Failed).failure)
    }

    @Test
    fun `a step whose command was told to carry on finishes Warned`() {
        val execution = execute(ConformanceScenario.CarriesOnAfterAFailure)
        checkCarryOnFlow(execution)

        val scenario = execution.scenario
        val step = onlyStepOf(execution, SECOND_COMMAND, "the second command")
        val outcome = outcomeOf(execution, step)
        assertWithMessage(
            "$scenario: the outcome of step $step, the second command's. The command fails and was told to carry on, so it must be Warned",
        ).that(outcome).isInstanceOf(StepOutcome.Warned::class.java)
        assertWithMessage("$scenario: the failure step $step carries. The caller did not cancel, so it must not be a Cancelled")
            .that((outcome as StepOutcome.Warned).failure).isNotInstanceOf(Cancelled::class.java)
    }

    @Test
    fun `a warned step has a screenshot`() {
        val execution = execute(ConformanceScenario.CarriesOnAfterAFailure)
        checkCarryOnFlow(execution)

        val step = onlyStepOf(execution, SECOND_COMMAND, "the second command")
        checkHasScreenshot(execution, step, "the second command's, which finishes Warned")
    }

    @Test
    fun `the flow carries on after a warned step`() {
        val execution = execute(ConformanceScenario.CarriesOnAfterAFailure)
        checkCarryOnFlow(execution)

        val scenario = execution.scenario
        // With no step of the second command that finishes there is nothing to read this from, and the Warned test says so.
        val warned = execution.stepsStarted.firstOrNull { it.commandId == SECOND_COMMAND }?.stepId ?: return
        val finishedAt = execution.events.indexOfFirst { it is StepFinished && it.stepId == warned }
        if (finishedAt < 0) return

        val after = execution.events.drop(finishedAt + 1).filterIsInstance<StepStarted>().filter {
            it.commandId == THIRD_COMMAND
        }
        assertWithMessage(
            "$scenario: the steps of the third command ($THIRD_COMMAND) that start after step $warned, the second command's, has finished. " +
                "The flow was told to carry on, so there must be one",
        ).that(after).isNotEmpty()
        assertWithMessage("$scenario: the outcomes of the third command's steps. Each must be Passed")
            .that(after.map { outcomeOf(execution, it.stepId) }.toSet()).containsExactly(StepOutcome.Passed)
    }

    @Test
    fun `a flow that carried on after a failure passes`() {
        val execution = execute(ConformanceScenario.CarriesOnAfterAFailure)
        checkCarryOnFlow(execution)

        checkPassed(execution, "The second command fails and was told to carry on, and every other command passes")
    }

    @Test
    fun `a retry has one step, and its command a step for each attempt`() {
        val execution = execute(ConformanceScenario.RetryPassesAtSecondAttempt)

        val scenario = execution.scenario
        val retry = retryOf(execution)
        val retryStep = onlyStepOf(execution, retry.id, "the retry")
        val attempts = execution.stepsStarted.filter { it.commandId == retry.subcommands.single().id }
        if (attempts.size == 1 && outcomeOf(execution, attempts.single().stepId) == StepOutcome.Passed) {
            fail(
                "${scenario.label}: the command inside the retry of the harness's flow must fail at its first attempt and pass at its " +
                    "second, but it has one step, which passed. Check the fake device. " +
                    "An executor that gives the failed attempt no step looks the same",
            )
        }
        assertWithMessage(
            "$scenario: the steps of the command inside the retry (${retry.subcommands.single().id}). " +
                "It fails in the first attempt and passes in the second, so it must have exactly two",
        ).that(attempts.map { it.stepId }).hasSize(2)
        assertWithMessage("$scenario: the parents of those two steps. Each must be the retry's step, $retryStep")
            .that(attempts.map { it.parentStepId }.toSet()).containsExactly(retryStep)
    }

    @Test
    fun `a failed attempt is Failed and the retry passes`() {
        val execution = execute(ConformanceScenario.RetryPassesAtSecondAttempt)

        val scenario = execution.scenario
        // With other step counts there is nothing to read this from, and the test before this one says so.
        val (retryStep, first, second) = retrySteps(execution) ?: return
        val firstOutcome = outcomeOf(execution, first)
        assertWithMessage(
            "$scenario: the outcome of step $first, the first attempt of the command inside the retry. " +
                "It failed, so it must be Failed, whatever the later attempt does",
        ).that(firstOutcome).isInstanceOf(StepOutcome.Failed::class.java)
        assertWithMessage("$scenario: the failure step $first carries. The caller did not cancel, so it must not be a Cancelled")
            .that((firstOutcome as StepOutcome.Failed).failure).isNotInstanceOf(Cancelled::class.java)
        assertWithMessage("$scenario: the outcome of step $second, the second attempt of the command inside the retry")
            .that(outcomeOf(execution, second)).isEqualTo(StepOutcome.Passed)
        assertWithMessage("$scenario: the outcome of step $retryStep, the retry's. Its second attempt passed, so it must be Passed")
            .that(outcomeOf(execution, retryStep)).isEqualTo(StepOutcome.Passed)
        assertWithMessage("$scenario: whether step $first, the first attempt, finished before step $second, the second, started")
            .that(execution.events.indexOfFirst { it is StepFinished && it.stepId == first })
            .isLessThan(execution.events.indexOfFirst { it is StepStarted && it.stepId == second })
        checkPassed(execution, "A step failed inside a retry that then passed. A Failed step does not by itself fail the flow")
    }

    @Test
    fun `a failed attempt has a screenshot`() {
        val execution = execute(ConformanceScenario.RetryPassesAtSecondAttempt)

        // With other step counts there is nothing to read this from, and the step count test says so.
        val (_, first, _) = retrySteps(execution) ?: return
        checkHasScreenshot(execution, first, "the first attempt of the command inside the retry, which fails")
    }

    /**
     * "The same failure" is equality of the two failure values: the same class, code, message, detail and any
     * other field. A parent that wraps or rewords its child's failure does not pass.
     */
    @Test
    fun `a step that holds a failed step fails with its failure`() {
        val execution = execute(ConformanceScenario.FailsInsideACommand)

        val scenario = execution.scenario
        val (holder, inside) = holderAndInside(execution)
        val holderStep = onlyStepOf(execution, holder.id, "the second command")
        val insideStep = onlyStepOf(execution, inside.id, "the command inside the second command")
        assertWithMessage("$scenario: the parent of step $insideStep, the inner command's. It must be the second command's step, $holderStep")
            .that(execution.stepsStarted.single { it.stepId == insideStep }.parentStepId).isEqualTo(holderStep)

        val insideOutcome = outcomeOf(execution, insideStep)
        assertWithMessage("$scenario: the outcome of step $insideStep, the inner command's, which fails")
            .that(insideOutcome).isInstanceOf(StepOutcome.Failed::class.java)
        val failure = (insideOutcome as StepOutcome.Failed).failure
        assertWithMessage("$scenario: the failure step $insideStep carries. The caller did not cancel, so it must not be a Cancelled")
            .that(failure).isNotInstanceOf(Cancelled::class.java)
        assertWithMessage(
            "$scenario: the outcome of step $holderStep, the second command's. A step inside it failed and nothing carries on, " +
                "so it must be Failed with that step's failure, equal to it in every field",
        ).that(outcomeOf(execution, holderStep)).isEqualTo(StepOutcome.Failed(failure))
        assertWithMessage("$scenario: whether step $insideStep, the inner command's, finished before step $holderStep, the second command's")
            .that(execution.events.indexOfFirst { it is StepFinished && it.stepId == insideStep })
            .isLessThan(execution.events.indexOfFirst { it is StepFinished && it.stepId == holderStep })
    }

    /** Nothing is asked of the second command's own step: an executor may capture a screenshot for it too. */
    @Test
    fun `a step that fails inside another command has a screenshot`() {
        val execution = execute(ConformanceScenario.FailsInsideACommand)

        // With no failed step inside the second command there is nothing to read this from, and the test before this one says so.
        val inner = failedStepInsideSecondCommand(execution) ?: return
        checkHasScreenshot(execution, inner.stepId, "which fails inside the second command")
    }

    @Test
    fun `a failure inside a command stops the commands after it`() {
        val execution = execute(ConformanceScenario.FailsInsideACommand)

        // With no failed step inside the second command there is nothing to read this from, and the failure test says so.
        val inner = failedStepInsideSecondCommand(execution) ?: return
        // A hook may still execute after a failure.
        val startedAfter = execution.events.drop(execution.events.indexOf(inner) + 1).filterIsInstance<StepStarted>().filter { step ->
            val inTheCommands = step.commandId.startsWith("/${CommandIds.FlowList.Commands.field}/")
            inTheCommands && step.commandId != SECOND_COMMAND && !step.commandId.startsWith("$SECOND_COMMAND/")
        }
        assertWithMessage(
            "${execution.scenario}: the steps of other commands that started after step ${inner.stepId} failed inside the second command. " +
                "Nothing carries on after the failure, so the commands after it must not execute",
        ).that(startedAfter.map { "step ${it.stepId} (${it.commandId})" }).isEmpty()
    }

    /**
     * What [ConformanceScenario.CarriesOnAfterAFailure] asks of the flow itself, so a flow that gets it wrong is
     * reported as the harness's mistake: exactly three top-level commands, the second holding no other
     * commands, and the third not skipped.
     */
    private fun checkCarryOnFlow(execution: Execution) {
        checkSecondCommandHoldsNothing(execution)
        val flow = try {
            harness.executor.readFlow(execution.flowFile)
        } catch (ignored: InvalidFlowException) {
            // A readFlow that throws for a flow that must load is the command id tests' to report.
            return
        }
        if (flow.commands.size != CARRY_ON_COMMANDS) {
            fail(
                "${execution.scenario.label}: the harness's flow must have exactly three top-level commands, " +
                    "but readFlow gives it ${flow.commands.size}",
            )
        }
        val third = execution.stepsStarted.filter { it.commandId == THIRD_COMMAND }.map { it.stepId }
        if (third.any { outcomeOf(execution, it) is StepOutcome.Skipped }) {
            fail("${execution.scenario.label}: the third command of the harness's flow must execute and pass, but its step was skipped")
        }
    }

    /** The id of the one step of a command that executes once. */
    private fun onlyStepOf(execution: Execution, commandId: String, what: String): Int {
        val steps = execution.stepsStarted.filter { it.commandId == commandId }.map { it.stepId }
        assertWithMessage("${execution.scenario}: the steps of $what ($commandId). It executes once, so it must have exactly one")
            .that(steps).hasSize(1)
        return steps.single()
    }

    /** The outcome a step finished with, or null if it has no `StepFinished`. */
    private fun outcomeOf(execution: Execution, stepId: Int): StepOutcome? =
        execution.events.filterIsInstance<StepFinished>().firstOrNull { it.stepId == stepId }?.outcome

    private fun checkHasScreenshot(execution: Execution, stepId: Int, what: String) {
        val stepsWithScreenshot = execution.events.filterIsInstance<ArtifactWritten>()
            .filter { it.kind == ArtifactKind.SCREENSHOT }.mapNotNull { it.stepId }
        assertWithMessage("${execution.scenario}: the steps with an ArtifactWritten of kind SCREENSHOT. Step $stepId, $what, must be among them")
            .that(stepsWithScreenshot).contains(stepId)
    }

    /** The result says the flow passed, with no failure. With no FlowFinished there is no result, and that rule's own tests say so. */
    private fun checkPassed(execution: Execution, why: String) {
        val reported = execution.reported ?: return
        assertWithMessage("${execution.scenario}: the verdict of the result FlowFinished carries. $why, so the flow must pass")
            .that(reported.verdict).isEqualTo(Verdict.Passed)
        assertWithMessage("${execution.scenario}: the failure of the result FlowFinished carries. A flow that passed has none")
            .that(reported.failure).isNull()
    }

    /** The retry of [ConformanceScenario.RetryPassesAtSecondAttempt]: the first command, which must hold exactly one command. */
    private fun retryOf(execution: Execution): CommandInfo {
        val retry = readFlow(execution).commands.firstOrNull()
        if (retry == null || retry.subcommands.size != 1 || retry.subflow != null) {
            fail(
                "${execution.scenario.label}: the first command of the harness's flow must be a retry that holds exactly one command, " +
                    "but readFlow gives ${retry?.let { "the command at ${it.place} ${it.subcommands.size} subcommands" } ?: "no command"}",
            )
        }
        return retry
    }

    /**
     * The ids of the retry's step and of the two steps of the command inside it, in the order they started.
     * Null when the step counts are not one and two.
     */
    private fun retrySteps(execution: Execution): Triple<Int, Int, Int>? {
        val retry = retryOf(execution)
        val retryStep = execution.stepsStarted.filter { it.commandId == retry.id }.map { it.stepId }.singleOrNull()
        val attempts = execution.stepsStarted.filter { it.commandId == retry.subcommands.single().id }.map { it.stepId }
        return if (retryStep == null || attempts.size != 2) null else Triple(retryStep, attempts[0], attempts[1])
    }

    /**
     * The second command of [ConformanceScenario.FailsInsideACommand] and the one command it holds: its one
     * subcommand, or the one command of its subflow.
     */
    private fun holderAndInside(execution: Execution): Pair<CommandInfo, CommandInfo> {
        val holder = readFlow(execution).commands.getOrNull(1)
        val inside = holder?.let {
            it.subcommands + it.subflow?.let { subflow -> subflow.onFlowStart + subflow.commands + subflow.onFlowComplete }.orEmpty()
        }
        if (holder == null || inside?.size != 1) {
            fail(
                "${execution.scenario.label}: the second command of the harness's flow must hold exactly one command, as a loop's one " +
                    "subcommand or as the one command of a subflow with no hooks, but readFlow gives it ${inside?.size ?: "no second command and"} commands",
            )
        }
        return holder to inside.single()
    }

    /**
     * The first `StepFinished` that says `Failed`, with a failure that is not a `Cancelled`, among the steps of
     * the commands inside the second command. Null when there is none, as in a flow whose second command holds
     * no commands.
     */
    private fun failedStepInsideSecondCommand(execution: Execution): StepFinished? {
        val inside = execution.stepsStarted.filter { it.commandId.startsWith("$SECOND_COMMAND/") }.map { it.stepId }.toSet()
        return execution.events.filterIsInstance<StepFinished>().firstOrNull { finished ->
            val failure = (finished.outcome as? StepOutcome.Failed)?.failure
            finished.stepId in inside && failure != null && failure !is Cancelled
        }
    }

    @Test
    fun `a step that is open when the flow is cancelled finishes as cancelled`() {
        val execution = execute(ConformanceScenario.WaitsUntilCancelled)

        val scenario = execution.scenario
        val finished = execution.events.filterIsInstance<StepFinished>().associateBy { it.stepId }
        assertWithMessage("$scenario: the steps that started and have no StepFinished")
            .that(execution.stepsStarted.map { it.stepId }.filterNot { it in finished }).isEmpty()

        val beforeCancel = execution.events.take(checkNotNull(execution.eventsBeforeCancel))
        val closedBeforeCancel = beforeCancel.filterIsInstance<StepFinished>().map { it.stepId }.toSet()
        val openAtCancel = beforeCancel.filterIsInstance<StepStarted>().map { it.stepId }.filterNot { it in closedBeforeCancel }
        if (openAtCancel.isEmpty()) {
            fail("${scenario.label}: the harness's flow must wait in its first step, but no step was open when the suite cancelled")
        }
        val notCancelled = openAtCancel.filterNot { (finished[it]?.outcome as? StepOutcome.Failed)?.failure is Cancelled }
        assertWithMessage(
            "$scenario: the steps that were open when the suite cancelled, $openAtCancel, and did not finish Failed with a Cancelled failure. " +
                "Their outcomes: ${notCancelled.map { finished[it]?.outcome }}",
        ).that(notCancelled).isEmpty()
    }

    /**
     * Read from the events alone, so it does not depend on when the suite's cancel arrived: once a step has
     * finished with a `Cancelled` failure, the executor knows of the cancel, and no step may start.
     */
    @Test
    fun `no step starts after a cancel`() {
        val execution = execute(ConformanceScenario.WaitsUntilCancelled)

        val cancelledAt = execution.events.indexOfFirst {
            ((it as? StepFinished)?.outcome as? StepOutcome.Failed)?.failure is Cancelled
        }
        // With no step that finishes as cancelled there is nothing to read this from, and the cancelled-step test says so.
        if (cancelledAt < 0) return
        val cancelledStep = (execution.events[cancelledAt] as StepFinished).stepId
        val startedAfter = execution.events.drop(cancelledAt + 1).filterIsInstance<StepStarted>()
        assertWithMessage("${execution.scenario}: the steps that started after step $cancelledStep finished with a Cancelled failure")
            .that(startedAfter.map { "step ${it.stepId} (${it.commandId})" }).isEmpty()
    }

    /**
     * The `StepFinished` of the second command's first step in [ConformanceScenario.SecondStepFails] that says
     * `Failed`, or null when there is none. A step that finishes with a `Cancelled` did not fail: the caller
     * stopped it.
     */
    private fun failedStepOfFailingCommand(execution: Execution): StepFinished? {
        val stepsOfCommand = execution.stepsStarted.filter { it.commandId == SECOND_COMMAND }.map { it.stepId }.toSet()
        return execution.events.filterIsInstance<StepFinished>().firstOrNull { finished ->
            val failure = (finished.outcome as? StepOutcome.Failed)?.failure
            finished.stepId in stepsOfCommand && failure != null && failure !is Cancelled
        }
    }

    /**
     * The tests that read the second command of [ConformanceScenario.SecondStepFails] and of
     * [ConformanceScenario.CarriesOnAfterAFailure] need it to hold no other commands, so that the step that
     * fails is a step of that command. A flow whose second command is a loop
     * or runs a subflow is the harness's mistake, and is reported as one.
     */
    private fun checkSecondCommandHoldsNothing(execution: Execution) {
        val flow = try {
            harness.executor.readFlow(execution.flowFile)
        } catch (ignored: InvalidFlowException) {
            // A readFlow that throws for a flow that must load is the command id tests' to report.
            return
        }
        val second = flow.commands.getOrNull(1) ?: return
        if (second.subcommands.isNotEmpty() || second.subflow != null) {
            fail(
                "${execution.scenario.label}: the second command of the harness's flow must hold no other commands, but readFlow gives " +
                    "the command at ${second.place} ${if (second.subflow != null) "a subflow" else "subcommands"}. " +
                    "The suite reads the failure and its screenshot from the steps of that command itself",
            )
        }
    }

    private fun checkParentIsOpen(scenario: ConformanceScenario, step: StepStarted, open: Set<Int>) {
        val parent = step.parentStepId ?: return
        assertWithMessage(
            "$scenario: step ${step.stepId} names step $parent as its parent. The steps that had started and not finished by then",
        ).that(open).contains(parent)
    }

    private fun checkNoChildIsOpen(scenario: ConformanceScenario, finished: StepFinished, open: Map<Int, Int?>) {
        assertWithMessage(
            "$scenario: step ${finished.stepId} finished. The steps that named it as their parent and had not finished by then",
        ).that(open.filterValues { it == finished.stepId }.keys).isEmpty()
    }

    /**
     * One execution of a scenario's flow: what the listener saw, what `execute` returned or threw, the output
     * directory it was given, and the workspace before and after (see [Bundle.snapshot]).
     *
     * @property manifestWhenFlowFinished the bytes of `manifest.json` when `FlowFinished` arrived, or null when
     * it was not a file then.
     * @property eventsBeforeCancel in the cancel scenario, how many events had arrived when the suite cancelled
     * the execution. Null in every other scenario.
     */
    private class Execution(
        val scenario: ConformanceScenario,
        val flowFile: FlowFile,
        val outputDir: Path,
        val events: List<FlowEvent>,
        val result: FlowExecutionResult?,
        val thrown: Throwable?,
        val workspaceBefore: Map<String, String>,
        val workspaceAfter: Map<String, String>,
        val manifestWhenFlowFinished: ByteArray?,
        val eventsBeforeCancel: Int?,
    ) {
        val stepsStarted: List<StepStarted> get() = events.filterIsInstance<StepStarted>()
        val flowsFinished: List<FlowFinished> get() = events.filterIsInstance<FlowFinished>()

        /** The verdict `execute` returned, or the one `FlowFinished` carried when `execute` threw. */
        val verdict: Verdict? get() = (result ?: flowsFinished.lastOrNull()?.result)?.verdict

        /**
         * The result the first `FlowFinished` carried, or null when none was sent. The artifact tests read this
         * one, because after a cancel `execute` returns nothing.
         */
        val reported: FlowExecutionResult? get() = flowsFinished.firstOrNull()?.result
    }

    /**
     * What `readFlow` gives for the flow of an execution, which must load. If it throws instead, the failure
     * says what the diagnostics are, whatever the exception's own message is.
     */
    private fun readFlow(execution: Execution): FlowInfo = try {
        harness.executor.readFlow(execution.flowFile)
    } catch (invalid: InvalidFlowException) {
        val diagnostics = invalid.diagnostics.joinToString("\n") { "  ${it.file}:${it.line}: ${it.message} (${it.code})" }
        fail("${execution.scenario}: readFlow threw InvalidFlowException for a flow that must load. Its diagnostics:\n$diagnostics", invalid)
    }

    /** Executes a scenario's flow and checks that the flow did what the scenario asks. */
    private fun execute(scenario: ConformanceScenario): Execution =
        run(scenario, withThrowingListener = false).also { checkScenario(it) }

    private fun run(scenario: ConformanceScenario, withThrowingListener: Boolean): Execution {
        val flowFile = writeFlow(scenario, harness.flow(scenario))
        // A new, empty folder that exists: the caller creates the output directory, not the executor.
        val outputDir = newDirectory("output")
        val options = FlowOptions(env = emptyMap(), outputDir = outputDir)
        val workspaceBefore = Bundle.snapshot(flowFile.workspaceRoot)
        val recorder = RecordingFlowListener(outputDir)
        val listeners = if (withThrowingListener) listOf(ThrowingListener, recorder) else listOf(recorder)
        val ended =
            runToEnd(scenario, recorder) { harness.executor.execute(flowFile, harness.device(), options, listeners) }
        return Execution(
            scenario,
            flowFile,
            outputDir,
            recorder.events,
            ended.outcome.getOrNull(),
            ended.outcome.exceptionOrNull(),
            workspaceBefore,
            workspaceAfter = Bundle.snapshot(flowFile.workspaceRoot),
            manifestWhenFlowFinished = recorder.manifestWhenFlowFinished,
            eventsBeforeCancel = ended.eventsBeforeCancel,
        )
    }

    /** How an execution ended, and whether the suite had cancelled it by then. */
    private class Ended(val outcome: Result<FlowExecutionResult>, val afterCancel: Boolean)

    /** How an execution ended, and in the cancel scenario how many events had arrived when the suite cancelled it. */
    private class Ran(val outcome: Result<FlowExecutionResult>, val eventsBeforeCancel: Int?)

    /**
     * Starts the execution and waits for it to end, for at most [WAIT_LIMIT]. In the cancel scenario it first
     * waits for the first step to start, then cancels the execution.
     */
    private fun runToEnd(
        scenario: ConformanceScenario,
        recorder: RecordingFlowListener,
        call: suspend () -> FlowExecutionResult,
    ): Ran = runBlocking {
        // The execution is not a child of this runBlocking, so an executor that hangs or ignores a cancel fails
        // the test after a bounded wait instead of hanging it.
        val scope = CoroutineScope(Dispatchers.Default)
        val ended = CompletableDeferred<Ended>()
        val job = scope.launch {
            val outcome = runCatching { call() }
            ended.complete(Ended(outcome, afterCancel = !isActive))
        }

        val cancels = scenario == ConformanceScenario.WaitsUntilCancelled
        var eventsBeforeCancel: Int? = null
        if (cancels) {
            val firstStepStarted = withTimeoutOrNull(WAIT_LIMIT) {
                while (recorder.events.none { it is StepStarted } && !ended.isCompleted) delay(POLL_INTERVAL)
            }
            if (firstStepStarted == null) {
                scope.cancel()
                fail("${scenario.label}: no StepStarted arrived within $WAIT_LIMIT")
            }
            // The first step waits on the device, so nothing arrives between this count and the cancel.
            eventsBeforeCancel = recorder.events.size
            job.cancel()
        }
        if (withTimeoutOrNull(WAIT_LIMIT) { job.join() } == null) {
            scope.cancel()
            fail("${scenario.label}: the execution did not end within $WAIT_LIMIT" + if (cancels) " of being cancelled" else "")
        }

        val end = ended.await()
        if (cancels && !end.afterCancel) failBecauseNothingWasCancelled(scenario, end.outcome)
        Ran(end.outcome, eventsBeforeCancel)
    }

    /** The cancel scenario's execution ended before the suite cancelled it, so no rule about a cancel can be checked. */
    private fun failBecauseNothingWasCancelled(scenario: ConformanceScenario, outcome: Result<FlowExecutionResult>): Nothing {
        val thrown = outcome.exceptionOrNull()
        if (thrown != null) {
            fail(
                "${scenario.label}: the execution ended before the suite cancelled it, because execute threw $thrown. " +
                    "The harness's flow must wait in its first step until the suite cancels it, and execute must not throw",
                thrown,
            )
        }
        fail(
            "${scenario.label}: the harness's flow must wait in its first step until the suite cancels it, " +
                "but the execution ended by itself with the verdict ${outcome.getOrNull()?.verdict}",
        )
    }

    private fun checkScenario(execution: Execution) {
        val scenario = execution.scenario
        when (scenario) {
            ConformanceScenario.Passes,
            ConformanceScenario.LoopOfThreePasses,
            ConformanceScenario.SubflowUsedTwice,
            -> checkVerdict(execution, Verdict.Passed, "pass")
            ConformanceScenario.SecondStepFails -> checkVerdict(execution, Verdict.Failed, "fail at its second step")
            ConformanceScenario.DoesNotLoad -> {
                val readFailure = runCatching { harness.executor.readFlow(execution.flowFile) }.exceptionOrNull()
                if (readFailure !is InvalidFlowException) {
                    fail("${scenario.label}: the harness's flow must not load, but readFlow did not throw InvalidFlowException")
                }
            }
            ConformanceScenario.FailsInsideACommand -> checkVerdict(execution, Verdict.Failed, "fail inside its second command")
            // The runner checks this scenario when it cancels: see runToEnd.
            ConformanceScenario.WaitsUntilCancelled -> Unit
            // That these two flows pass is a rule, which their own tests check: a step in them fails, and an
            // executor that fails the flow for it has broken the rule. So a wrong verdict is not the harness's.
            ConformanceScenario.CarriesOnAfterAFailure, ConformanceScenario.RetryPassesAtSecondAttempt -> Unit
        }
    }

    /**
     * An execution that reported no verdict at all broke a rule, and the rule's own test says so. Only a verdict
     * that is there and wrong points at the harness's flow.
     */
    private fun checkVerdict(execution: Execution, expected: Verdict, mustDo: String) {
        val verdict = execution.verdict ?: return
        if (verdict != expected) {
            fail("${execution.scenario.label}: the harness's flow must $mustDo, but its verdict was $verdict")
        }
    }

    /** Every command id in a flow, in the order written: hooks, commands, and what is inside each command. */
    private fun commandIds(flow: FlowInfo): List<String> = commandsIn(flow).map { it.id }

    /** Where a command is written, for a failure message. */
    private val CommandInfo.place: String get() = "${file.fileName}:$startLine"

    /** Every command in a flow, in the order written: hooks, commands, and what is inside each command. */
    private fun commandsIn(flow: FlowInfo): List<CommandInfo> =
        (flow.onFlowStart + flow.commands + flow.onFlowComplete).flatMap { commandsIn(it) }

    /**
     * The commands that execute once when every step passes: a flow's commands and hooks, and those of the
     * subflows they run. Nothing inside a command's subcommands is among them, since a loop or a retry decides
     * how often those execute.
     */
    private fun commandsThatExecuteOnce(flow: FlowInfo): List<CommandInfo> =
        (flow.onFlowStart + flow.commands + flow.onFlowComplete).flatMap { command ->
            listOf(command) + command.subflow?.let { commandsThatExecuteOnce(it) }.orEmpty()
        }

    private fun commandsIn(command: CommandInfo): List<CommandInfo> =
        listOf(command) + command.subcommands.flatMap { commandsIn(it) } + command.subflow?.let { commandsIn(it) }.orEmpty()

    private fun writeFlow(scenario: ConformanceScenario, flow: ScenarioFlow): FlowFile {
        // A real path, so an executor that resolves symbolic links and one that does not report the same files.
        val root = newDirectory("workspace").toRealPath()
        for ((relativePath, text) in flow.files) {
            val file = root.resolve(relativePath)
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
        if (flow.main !in flow.files) {
            fail("${scenario.label}: the harness's flow names ${flow.main} as its main file, but its files are ${flow.files.keys}")
        }
        return FlowFile(path = root.resolve(flow.main), workspaceRoot = root)
    }

    private fun newDirectory(name: String): Path {
        executionCount += 1
        return Files.createDirectories(tempDir.resolve("$name-$executionCount"))
    }

    private val ConformanceScenario.label: String get() = "Scenario `$name`"

    /** A listener that throws from every method. */
    private object ThrowingListener : FlowListener {
        override suspend fun onFlowStarted(event: FlowStarted) = error("This listener throws on purpose")

        override suspend fun onStepStarted(event: StepStarted) = error("This listener throws on purpose")

        override suspend fun onStepFinished(event: StepFinished) = error("This listener throws on purpose")

        override suspend fun onArtifactWritten(event: ArtifactWritten) = error("This listener throws on purpose")

        override suspend fun onFlowFinished(event: FlowFinished) = error("This listener throws on purpose")
    }

    private companion object {
        val WAIT_LIMIT = 30.seconds
        val POLL_INTERVAL = 10.milliseconds
        const val LOOP_PASSES = 3
        const val CARRY_ON_COMMANDS = 3

        val FIRST_COMMAND = CommandIds.inFlow(CommandIds.FlowList.Commands, 0)

        /** The id of the second top-level command, which is the one that fails in the scenarios where a flow fails. */
        val SECOND_COMMAND = CommandIds.inFlow(CommandIds.FlowList.Commands, 1)
        val THIRD_COMMAND = CommandIds.inFlow(CommandIds.FlowList.Commands, 2)
    }
}
