package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.ArtifactWritten
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FlowEvent
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.utils.artifacts.ArtifactKind
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What the Maestro 2 executor's events say, for the rules the conformance suite does not check. */
class Maestro2ExecutionEventsTest {

    @TempDir
    lateinit var tempDir: Path

    private val workspace by lazy { TestWorkspace(tempDir) }

    @Test
    fun `every event carries the flow id`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertVisible: Not on the screen
            """,
            relativePath = "flows/login.yaml",
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.events.map { it::class }.toSet()).containsExactly(
            FlowStarted::class,
            StepStarted::class,
            StepFinished::class,
            ArtifactWritten::class,
            FlowFinished::class,
        )
        assertThat(ran.events.map { it.flowId }.toSet()).containsExactly("flows/login.yaml")
    }

    @Test
    fun `FlowStarted is the first event and carries the name, the tags and the evaluated app id`() {
        val flow = workspace.flow(
            """
            appId: ${'$'}{APP_ID}
            name: Log in
            tags:
              - smoke
              - login
            env:
              APP_ID: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.events.first()).isInstanceOf(FlowStarted::class.java)
        val started = ran.flowStarted.single()
        assertThat(started.name).isEqualTo("Log in")
        assertThat(started.tags).containsExactly("smoke", "login").inOrder()
        assertThat(started.appId).isEqualTo(FakeDevices.APP_ID)
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `FlowStarted names the flow after its file when the config has no name`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "checkout.yaml",
        )

        val started = Executions.execute(workspace, flow).flowStarted.single()

        assertThat(started.name).isEqualTo("checkout")
        assertThat(started.tags).isEmpty()
        assertThat(started.appId).isEqualTo(FakeDevices.APP_ID)
    }

    @Test
    fun `StepStarted carries the description with values filled in, and readFlow the description as written`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              NAME: Ada
            ---
            - inputText: ${'$'}{NAME}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(Executions.executor().readFlow(flow).commands.single().description).isEqualTo("Input text \${NAME}")
        assertThat(ran.step("/commands/0").description).isEqualTo("Input text Ada")
    }

    @Test
    fun `a step whose command does not evaluate starts with the description as written and fails at once`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - inputText: ${'$'}{notDefined.anywhere}
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        val step = ran.step("/commands/0")
        assertThat(step.description).isEqualTo("Input text \${notDefined.anywhere}")
        val finished = ran.finished(step)
        assertThat((finished.outcome as StepOutcome.Failed).failure).isInstanceOf(ScriptFailed::class.java)
        val steps = ran.events.filter { it is StepStarted || it is StepFinished }
        assertThat(steps).containsExactly(step, finished).inOrder()
    }

    @Test
    fun `a hook gets no step, and a hook's commands have the parent of what is around the hook`() {
        // The subflow's start hook presses back because Orchestra executes a subflow's commands only when its
        // start hook changed something on the device: after a hook of assertions alone it skips them.
        workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            onFlowStart:
              - back
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowStart:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - runFlow: sub.yaml
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        // Six commands are written, so there are six steps: none for a hook itself.
        assertThat(ran.commandIds).containsExactly(
            "/onFlowStart/0",
            "/commands/0",
            "/commands/0/subflow/onFlowStart/0",
            "/commands/0/subflow/commands/0",
            "/commands/0/subflow/onFlowComplete/0",
            "/onFlowComplete/0",
        ).inOrder()
        val runFlow = ran.step("/commands/0").stepId
        assertThat(
            ran.stepsStarted.map {
                it.parentStepId
            }
        ).containsExactly(null, null, runFlow, runFlow, runFlow, null).inOrder()
        assertThat(ran.stepsStarted.map { it.name }.toSet()).containsExactly("assertVisible", "runFlow", "back")
    }

    @Test
    fun `the commands the parser inserts for an env get no step and take no command id`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              OUTER: ${FakeDevices.VISIBLE_TEXT}
            ---
            - runFlow:
                env:
                  INNER: ${FakeDevices.VISIBLE_TEXT}
                commands:
                  - assertVisible: ${'$'}{INNER}
                  - assertVisible: ${'$'}{OUTER}
            - assertVisible: ${'$'}{OUTER}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.commandIds)
            .containsExactly("/commands/0", "/commands/0/subcommands/0", "/commands/0/subcommands/1", "/commands/1").inOrder()
        assertThat(ran.stepsStarted.map { it.stepId }).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(ran.stepsStarted.map { it.parentStepId }).containsExactly(null, 0, 0, null).inOrder()
        assertThat(ran.stepsStarted.map { it.name }).containsNoneOf("defineVariables", "applyConfiguration")
        val read = Executions.executor().readFlow(flow)
        assertThat(read.commands.map { it.id }).containsExactly("/commands/0", "/commands/1").inOrder()
        assertThat(
            read.commands[0].subcommands.map {
                it.id
            }
        ).containsExactly("/commands/0/subcommands/0", "/commands/0/subcommands/1").inOrder()
    }

    @Test
    fun `a retry gets one step, every attempt's steps are inside it, and it fails with the last attempt's failure`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - retry:
                maxRetries: 2
                commands:
                  - assertVisible: ${FakeDevices.VISIBLE_TEXT}
                  - assertVisible: Not on the screen
            """,
        )

        val ran = Executions.execute(workspace, flow)

        val retry = ran.step("/commands/0")
        assertThat(retry.name).isEqualTo("retry")
        assertThat(retry.parentStepId).isNull()
        val attempts = ran.steps("/commands/0/subcommands/1")
        assertThat(attempts).hasSize(3)
        assertThat(ran.steps("/commands/0/subcommands/0")).hasSize(3)
        assertThat(ran.stepsStarted.filter { it !== retry }.map { it.parentStepId }.toSet()).containsExactly(retry.stepId)
        val attemptFailures = attempts.map { (ran.finished(it).outcome as StepOutcome.Failed).failure }
        assertThat(ran.failure("/commands/0")).isSameInstanceAs(attemptFailures.last())
        assertThat(ran.result?.failure).isSameInstanceAs(attemptFailures.last())
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a retry whose second attempt passes is Passed, and the first attempt's step stays Failed`() {
        var looks = 0
        val driver = object : FakeDevices.WaitingFakeDriver() {
            // The first back press fails as a command failure, the second works.
            override fun backPress() {
                if (looks++ == 0) throw maestro.MaestroException.UnableToLaunchApp("not yet")
                super.backPress()
            }
        }
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - retry:
                maxRetries: 1
                commands:
                  - back
            """,
        )

        val ran = Executions.execute(workspace, flow, FakeDevices.device(driver))

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.outcome("/commands/0")).isEqualTo(StepOutcome.Passed)
        val attempts = ran.steps("/commands/0/subcommands/0").map { ran.finished(it).outcome }
        assertThat(attempts).hasSize(2)
        assertThat(attempts[0]).isInstanceOf(StepOutcome.Failed::class.java)
        assertThat(attempts[1]).isEqualTo(StepOutcome.Passed)
        // The attempt that failed has the screenshot a failed step gets, though the flow passed.
        val failedAttempt = ran.steps("/commands/0/subcommands/0").first().stepId
        assertThat(ran.artifacts.filter { it.stepId == failedAttempt }.map { it.kind })
            .containsExactly(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
    }

    @Test
    fun `a loop and a runFlow whose child failed finish Failed with the child's failure`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow:
                commands:
                  - repeat:
                      times: 2
                      commands:
                        - assertVisible: Not on the screen
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.commandIds)
            .containsExactly("/commands/0", "/commands/0/subcommands/0", "/commands/0/subcommands/0/subcommands/0").inOrder()
        assertThat(ran.stepsStarted.map { it.parentStepId }).containsExactly(null, 0, 1).inOrder()
        val child = ran.failure("/commands/0/subcommands/0/subcommands/0")
        assertThat(child).isInstanceOf(ExpectationFailed::class.java)
        assertThat(ran.failure("/commands/0/subcommands/0")).isSameInstanceAs(child)
        assertThat(ran.failure("/commands/0")).isSameInstanceAs(child)
        assertThat(ran.result?.failure).isSameInstanceAs(child)
        // Innermost first: a step does not finish while a step inside it is open.
        assertThat(ran.stepsFinished.map { it.stepId }).containsExactly(2, 1, 0).inOrder()
        assertThat(ran.stepsFinished.map { it.failure }.toSet()).containsExactly(child)
    }

    @Test
    fun `an optional runFlow, repeat or retry whose command fails is Warned with that command's failure, and the flow goes on`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow:
                optional: true
                commands:
                  - assertVisible: Not on the screen
                  - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - repeat:
                times: 2
                optional: true
                commands:
                  - assertVisible: Not on the screen
            - retry:
                maxRetries: 1
                optional: true
                commands:
                  - assertVisible: Not on the screen
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.result?.failure).isNull()
        assertThat(ran.outcome("/commands/3")).isEqualTo(StepOutcome.Passed)
        for (container in listOf("/commands/0", "/commands/1", "/commands/2")) {
            val inside = ran.steps("$container/subcommands/0").map { (ran.finished(it).outcome as StepOutcome.Failed).failure }
            val warned = ran.finished(ran.step(container))
            // The container carries the failure of the step inside it that made it fail: the last attempt's, for the retry.
            assertWithMessage(container).that((warned.outcome as StepOutcome.Warned).failure).isSameInstanceAs(inside.last())
            assertWithMessage(container).that(warned.failure).isSameInstanceAs(inside.last())
            assertWithMessage(container).that(inside.last()).isInstanceOf(ExpectationFailed::class.java)
        }
        // A failure inside ends the container: the runFlow's second command and the repeat's second pass do not execute.
        assertThat(ran.steps("/commands/0/subcommands/1")).isEmpty()
        assertThat(ran.steps("/commands/1/subcommands/0")).hasSize(1)
        assertThat(ran.steps("/commands/2/subcommands/0")).hasSize(2)
    }

    /**
     * `Orchestra` executes a subflow's commands only when its `onFlowStart` hook changed something on the
     * device. After a hook of assertions alone it skips them and the `runFlow` still passes. The commands that
     * did not execute get no step, which is all the events say about it.
     */
    @Test
    fun `a subflow whose commands Orchestra skips has steps for its hooks only, and its runFlow passes`() {
        workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            onFlowStart:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - assertVisible: Not on the screen
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow: sub.yaml
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.commandIds)
            .containsExactly("/commands/0", "/commands/0/subflow/onFlowStart/0", "/commands/0/subflow/onFlowComplete/0").inOrder()
        assertThat(ran.stepsFinished.map { it.outcome }.toSet()).containsExactly(StepOutcome.Passed)
        assertThat(Executions.executor().readFlow(flow).commands.single().subflow?.commands?.map { it.id })
            .containsExactly("/commands/0/subflow/commands/0")
    }

    @Test
    fun `an optional command that fails is Warned with its failure, has its screenshot and hierarchy, and the flow goes on`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible:
                text: Not on the screen
                optional: true
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.result?.failure).isNull()
        val warned = ran.finished(ran.step("/commands/0"))
        val failure = (warned.outcome as StepOutcome.Warned).failure
        assertThat(failure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(failure.code).isEqualTo("expectation_failed")
        assertThat(failure.message).contains("Not on the screen")
        assertThat(warned.failure).isSameInstanceAs(failure)
        assertThat(ran.outcome("/commands/1")).isEqualTo(StepOutcome.Passed)

        val ofStep = ran.artifacts.filter { it.stepId == warned.stepId }
        assertThat(ofStep.map { it.kind }).containsExactly(ArtifactKind.SCREENSHOT, ArtifactKind.SCREEN_HIERARCHY)
        val screenshot = Files.readAllBytes(
            ran.outputDir.resolve(
                ofStep.single {
                    it.kind == ArtifactKind.SCREENSHOT
                }.relativePath
            )
        )
        assertThat(screenshot.take(PNG_SIGNATURE.size)).isEqualTo(PNG_SIGNATURE)
        // The passed step has no file of its own.
        assertThat(ran.artifacts.filter { it.stepId == ran.step("/commands/1").stepId }).isEmpty()
    }

    @Test
    fun `a command whose condition is false is Skipped, with a reason and no failure`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow:
                when:
                  true: ${'$'}{1 == 2}
                commands:
                  - assertVisible: Not on the screen
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.commandIds).containsExactly("/commands/0")
        val finished = ran.finished(ran.step("/commands/0"))
        assertThat((finished.outcome as StepOutcome.Skipped).reason).isNotEmpty()
        assertThat(finished.failure).isNull()
    }

    @Test
    fun `console output is on the step that printed it, also inside a runFlow and for each pass of a loop`() {
        workspace.write("print.js", "console.log('from the file')\nconsole.log('second line')")
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - evalScript: ${'$'}{console.log('top')}
            - runFlow:
                commands:
                  - evalScript: ${'$'}{console.log('inside')}
                  - runScript: print.js
            - repeat:
                times: 2
                commands:
                  - evalScript: ${'$'}{console.log('pass')}
            - evalScript: ${'$'}{console.log('top')}
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        fun printed(commandId: String) = ran.steps(commandId).map { ran.finished(it).consoleOutput }
        assertThat(printed("/commands/0")).containsExactly(listOf("top"))
        assertThat(printed("/commands/1")).containsExactly(emptyList<String>())
        assertThat(printed("/commands/1/subcommands/0")).containsExactly(listOf("inside"))
        assertThat(printed("/commands/1/subcommands/1")).containsExactly(listOf("from the file", "second line"))
        assertThat(printed("/commands/2")).containsExactly(emptyList<String>())
        // One line per pass, not the lines of the passes before as well.
        assertThat(printed("/commands/2/subcommands/0")).containsExactly(listOf("pass"), listOf("pass")).inOrder()
        // A second command with the same content does not start with the first one's line.
        assertThat(printed("/commands/3")).containsExactly(listOf("top"))
        assertThat(printed("/commands/4")).containsExactly(emptyList<String>())
    }

    @Test
    fun `what a repeat's condition prints is on the repeat's step, and what its commands print is on theirs`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - repeat:
                times: 2
                while:
                  true: ${'$'}{console.log('condition') || true}
                commands:
                  - evalScript: ${'$'}{console.log('pass')}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        // The condition is evaluated before each of the two passes, and once more to end the loop.
        assertThat(ran.finished(ran.step("/commands/0")).consoleOutput).containsExactly("condition", "condition", "condition")
        assertThat(ran.steps("/commands/0/subcommands/0").map { ran.finished(it).consoleOutput })
            .containsExactly(listOf("pass"), listOf("pass"))
    }

    @Test
    fun `a cancel during a nested step finishes every open step as cancelled, innermost first`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - repeat:
                times: 2
                commands:
                  - runFlow:
                      commands:
                        - openLink: ${FakeDevices.LINK_THAT_NEVER_OPENS}
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        val waiting = "/commands/1/subcommands/0/subcommands/0"

        val ran = Executions.executeAndCancel(workspace, flow, waiting)

        assertThat(ran.thrown).isInstanceOf(CancellationException::class.java)
        assertThat(ran.result).isNull()
        assertThat(ran.commandIds).containsExactly("/commands/0", "/commands/1", "/commands/1/subcommands/0", waiting).inOrder()
        assertThat(ran.outcome("/commands/0")).isEqualTo(StepOutcome.Passed)
        val afterCancel = ran.stepsFinished.drop(1)
        assertThat(afterCancel.map { it.stepId }).containsExactly(3, 2, 1).inOrder()
        for (finished in afterCancel) {
            val failure = (finished.outcome as StepOutcome.Failed).failure
            assertThat(failure).isInstanceOf(Cancelled::class.java)
            assertThat(failure.code).isEqualTo("cancelled")
            assertThat(finished.failure).isSameInstanceAs(failure)
        }
        // Nothing is captured for a cancelled step, and the hook does not execute after a cancel.
        assertThat(ran.artifacts.mapNotNull { it.stepId }).isEmpty()
        val last = ran.events.last() as FlowFinished
        assertThat(last.result.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(last.result.failure).isInstanceOf(Cancelled::class.java)
        assertThat(Bundle.readManifest(ran.outputDir)).isEqualTo(last.result.artifacts)
    }

    @Test
    fun `a listener that throws does not keep an event from the listeners after it`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertVisible: Not on the screen
            """,
        )
        val thrower = object : FlowListener {
            override suspend fun onFlowStarted(event: FlowStarted) = error("on purpose")
            override suspend fun onStepStarted(event: StepStarted) = error("on purpose")
            override suspend fun onStepFinished(event: StepFinished) = error("on purpose")
            override suspend fun onArtifactWritten(event: ArtifactWritten) = throw CancellationException("on purpose")
            override suspend fun onFlowFinished(event: FlowFinished) = error("on purpose")
        }

        val undisturbed = Executions.execute(workspace, flow)
        val disturbed = Executions.execute(workspace, flow, listenersBefore = listOf(thrower))

        assertThat(disturbed.thrown).isNull()
        assertThat(disturbed.result?.verdict).isEqualTo(Verdict.Failed)
        assertThat(disturbed.events.map { shape(it) }).containsExactlyElementsIn(undisturbed.events.map { shape(it) }).inOrder()
    }

    @Test
    fun `readFlow and execute share no state, so two executors give the same ids`() {
        workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow: sub.yaml
            - runFlow: sub.yaml
            """,
        )
        val reader = Executions.executor()
        val runner = Executions.executor()

        val read = reader.readFlow(flow)
        val first = Executions.execute(workspace, flow, executor = runner)
        val second = Executions.execute(workspace, flow, executor = runner)

        val ids =
            listOf("/commands/0", "/commands/0/subflow/commands/0", "/commands/1", "/commands/1/subflow/commands/0")
        assertThat(
            read.commands.flatMap {
                listOf(it.id) + it.subflow!!.commands.map { inside -> inside.id }
            }
        ).containsExactlyElementsIn(ids).inOrder()
        assertThat(first.commandIds).containsExactlyElementsIn(ids).inOrder()
        // The second execution counts its steps from 0 again, and a read in between changes nothing.
        assertThat(reader.readFlow(flow)).isEqualTo(read)
        assertThat(
            second.stepsStarted.map {
                it.stepId to it.commandId
            }
        ).containsExactlyElementsIn(first.stepsStarted.map { it.stepId to it.commandId }).inOrder()
    }

    /** An event without its times and its result, so two executions of one flow compare equal. */
    private fun shape(event: FlowEvent): String = when (event) {
        is FlowStarted -> "FlowStarted ${event.name}"
        is StepStarted -> "StepStarted ${event.stepId} ${event.commandId} ${event.parentStepId}"
        is StepFinished -> "StepFinished ${event.stepId} ${event.outcome::class.simpleName}"
        is ArtifactWritten -> "ArtifactWritten ${event.stepId} ${event.kind}"
        is FlowFinished -> "FlowFinished ${event.result.verdict}"
    }

    private companion object {
        val PNG_SIGNATURE = listOf(0x89, 0x50, 0x4E, 0x47).map { it.toByte() }
    }
}
