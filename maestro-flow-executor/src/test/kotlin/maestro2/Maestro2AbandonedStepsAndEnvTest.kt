package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import maestro.DeviceUnreachableException
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path

/**
 * Two things `Orchestra` does not report as a failed command: a command it abandons without reporting a
 * finish, after which it still executes the `onFlowComplete` hooks, and an `env` that does not evaluate.
 */
class Maestro2AbandonedStepsAndEnvTest {

    @TempDir
    lateinit var tempDir: Path

    private val workspace by lazy { TestWorkspace(tempDir) }

    /** A device whose `openLink` throws [thrown] for [GONE]. Orchestra reports no finish for a command that throws either of the two kinds used here. */
    private fun deviceThatThrows(thrown: () -> Throwable) = FakeDevices.device(
        object : FakeDevices.WaitingFakeDriver() {
            override fun openLink(link: String, appId: String?, autoVerify: Boolean, browser: Boolean) {
                if (link == GONE) throw thrown()
                super.openLink(link, appId, autoVerify, browser)
            }
        },
    )

    private val abandoning: Map<String, () -> Throwable> = mapOf(
        "the device went away" to { DeviceUnreachableException("openLink", IOException("gone")) },
        "a cancellation nobody asked for" to { CancellationException("timed out inside") },
    )

    @Test
    fun `a top-level hook command after an abandoned command has no parent, and the abandoned step finishes last with the flow's failure`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - openLink: $GONE
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        for ((what, thrown) in abandoning) {
            val ran = Executions.execute(workspace, flow, deviceThatThrows(thrown))

            assertWithMessage(what).that(ran.thrown).isNull()
            assertWithMessage(what).that(ran.stepsStarted.map { Triple(it.stepId, it.commandId, it.parentStepId) }).containsExactly(
                Triple(0, "/commands/0", null),
                Triple(1, "/onFlowComplete/0", null),
            ).inOrder()
            assertWithMessage(what).that(ran.stepsFinished.map { it.stepId }).containsExactly(1, 0).inOrder()
            assertWithMessage(what).that(ran.outcome("/onFlowComplete/0")).isEqualTo(StepOutcome.Passed)
            assertWithMessage(what).that(ran.failure("/commands/0")).isSameInstanceAs(ran.result?.failure)
            assertWithMessage(what).that(ran.result?.verdict).isEqualTo(Verdict.Errored)
        }
        val gone = Executions.execute(workspace, flow, deviceThatThrows(abandoning.getValue("the device went away")))
        assertThat(gone.result?.failure).isInstanceOf(DeviceUnavailable::class.java)
        val timedOut = Executions.execute(workspace, flow, deviceThatThrows(abandoning.getValue("a cancellation nobody asked for")))
        assertThat(timedOut.result?.failure).isInstanceOf(InternalError::class.java)
    }

    @Test
    fun `a subflow's hook command after an abandoned command has the runFlow step as parent, not the abandoned step`() {
        workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - openLink: $GONE
            """,
        )
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - runFlow: sub.yaml
            """,
        )

        for ((what, thrown) in abandoning) {
            val ran = Executions.execute(workspace, flow, deviceThatThrows(thrown))

            assertWithMessage(what).that(ran.thrown).isNull()
            assertWithMessage(what).that(ran.stepsStarted.map { Triple(it.stepId, it.commandId, it.parentStepId) }).containsExactly(
                Triple(0, "/commands/0", null),
                Triple(1, "/commands/0/subflow/commands/0", 0),
                Triple(2, "/commands/0/subflow/onFlowComplete/0", 0),
                Triple(3, "/onFlowComplete/0", null),
            ).inOrder()
            // The hooks' steps pass. The abandoned step and the runFlow around it finish at the end, innermost first.
            assertWithMessage(what).that(ran.stepsFinished.map { it.stepId }).containsExactly(2, 3, 1, 0).inOrder()
            val failure = ran.result?.failure
            assertWithMessage(what).that(ran.failure("/commands/0/subflow/commands/0")).isSameInstanceAs(failure)
            assertWithMessage(what).that(ran.failure("/commands/0")).isSameInstanceAs(failure)
            assertWithMessage(what).that(ran.result?.verdict).isEqualTo(Verdict.Errored)
        }
    }

    @Test
    fun `a flow env that does not evaluate fails the flow with no step for it, and only the complete hook executes`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              BROKEN: ${'$'}{notDefined.anywhere}
            onFlowStart:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            onFlowComplete:
              - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.thrown).isNull()
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        val failure = ran.result?.failure
        assertThat(failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(failure?.code).isEqualTo("script_threw")
        assertThat(failure?.message).contains("anywhere")
        // The flow loaded, so it started. As with `maestro test`, the start hook and the commands do not execute and the complete hook does.
        assertThat(ran.flowStarted.single().appId).isEqualTo(FakeDevices.APP_ID)
        assertThat(ran.events.first()).isSameInstanceAs(ran.flowStarted.single())
        assertThat(ran.commandIds).containsExactly("/onFlowComplete/0")
        assertThat(ran.outcome("/onFlowComplete/0")).isEqualTo(StepOutcome.Passed)
    }

    @Test
    fun `a runFlow env that does not evaluate fails the runFlow step and the flow, for a file and for inline commands`() {
        workspace.write(
            "sub.yaml",
            """
            appId: ${FakeDevices.APP_ID}
            onFlowStart:
              - back
            onFlowComplete:
              - back
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )
        val file = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - runFlow:
                file: sub.yaml
                env:
                  BROKEN: ${'$'}{notDefined.anywhere}
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "file.yaml",
        )
        val inline = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - runFlow:
                env:
                  BROKEN: ${'$'}{notDefined.anywhere}
                commands:
                  - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "inline.yaml",
        )

        for (flow in listOf(file, inline)) {
            val ran = Executions.execute(workspace, flow)

            assertWithMessage("${flow.path}").that(ran.result?.verdict).isEqualTo(Verdict.Failed)
            assertWithMessage("${flow.path}").that(ran.result?.failure).isInstanceOf(ScriptFailed::class.java)
            // Nothing inside the runFlow executes, its hooks included, and nothing after it.
            assertWithMessage("${flow.path}").that(ran.commandIds).containsExactly("/commands/0", "/commands/1").inOrder()
            assertWithMessage("${flow.path}").that(ran.failure("/commands/1")).isSameInstanceAs(ran.result?.failure)
        }
    }

    @Test
    fun `an env that evaluates is unaffected, at the top level and on a runFlow`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            env:
              GREETING: ${'$'}{'${FakeDevices.VISIBLE_TEXT}'.trim()}
            ---
            - assertVisible: ${'$'}{GREETING}
            - runFlow:
                env:
                  INNER: ${'$'}{GREETING + ''}
                commands:
                  - assertVisible: ${'$'}{INNER}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.commandIds).containsExactly("/commands/0", "/commands/1", "/commands/1/subcommands/0").inOrder()
        assertThat(ran.stepsFinished.map { it.outcome }.toSet()).containsExactly(StepOutcome.Passed)
    }

    private companion object {
        const val GONE = "gone://now"
    }
}
