package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import maestro.DeviceUnreachableException
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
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
 * finish, after which it still executes the `onFlowComplete` hooks, and an `env` that does not evaluate. The
 * tests named "known limit" pin what happens today where that is not what a caller would want.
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

    /** A subflow that loses the device in its one command, and whose complete hook then fails an assertion. */
    private fun writeSubflowThatLosesTheDeviceAndFailsItsHook() = workspace.write(
        "lost.yaml",
        """
        appId: ${FakeDevices.APP_ID}
        onFlowComplete:
          - assertVisible: Not on the screen
        ---
        - openLink: $GONE
        """,
    )

    /**
     * Pins a limit, not what anyone wants. `Orchestra` still executes a subflow's complete hook after the
     * device went away inside it, and when the hook fails it reports the hook's failure for the `runFlow` in
     * place of the lost device. An optional `runFlow` is then only warned, and the flow goes on and can pass.
     */
    @Test
    fun `known limit - a lost device inside an optional runFlow is hidden when the subflow's complete hook fails, and the flow passes`() {
        writeSubflowThatLosesTheDeviceAndFailsItsHook()
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow:
                file: lost.yaml
                optional: true
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow, deviceThatThrows(abandoning.getValue("the device went away")))

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Passed)
        assertThat(ran.result?.failure).isNull()
        val hookFailure = ran.failure("/commands/0/subflow/onFlowComplete/0")
        assertThat(hookFailure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(ran.outcome("/commands/0")).isEqualTo(StepOutcome.Warned(hookFailure))
        // The step that lost the device was never reported as finished, so it ends when the runFlow does, with no failure of its own.
        val abandoned = ran.failure("/commands/0/subflow/commands/0")
        assertThat(abandoned).isInstanceOf(InternalError::class.java)
        assertThat(abandoned.code).isEqualTo("internal_error")
        assertThat(ran.outcome("/commands/1")).isEqualTo(StepOutcome.Passed)
        val failures = ran.stepsFinished.mapNotNull { it.failure }
        assertThat(failures.filterIsInstance<DeviceUnavailable>()).isEmpty()
    }

    /** Pins a limit as the test above does: inside a `retry`, the attempt that lost the device is made again. */
    @Test
    fun `known limit - a lost device inside a retry is retried when the subflow's complete hook fails`() {
        writeSubflowThatLosesTheDeviceAndFailsItsHook()
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - retry:
                maxRetries: 1
                commands:
                  - runFlow: lost.yaml
            """,
        )

        val ran = Executions.execute(workspace, flow, deviceThatThrows(abandoning.getValue("the device went away")))

        // Two attempts, each of which lost the device. The flow fails with the hook's failure, not as Errored.
        assertThat(ran.steps("/commands/0/subcommands/0")).hasSize(2)
        assertThat(ran.steps("/commands/0/subcommands/0/subflow/commands/0")).hasSize(2)
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        assertThat(ran.result?.failure).isInstanceOf(ExpectationFailed::class.java)
        assertThat(ran.stepsFinished.mapNotNull { it.failure }.filterIsInstance<DeviceUnavailable>()).isEmpty()
    }

    /**
     * Pins a limit. The app id is an expression, and the `env` fails before `Orchestra` evaluates it, so the
     * executor never learns which app the flow names. It reports none. The text as written is not an app id,
     * and the app id option is not what this flow would have used.
     */
    @Test
    fun `known limit - FlowStarted names no app when the flow's app id is an expression and its env does not evaluate`() {
        val flow = workspace.flow(
            """
            appId: ${'$'}{APP}
            env:
              BROKEN: ${'$'}{notDefined.anywhere}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow) {
            it.copy(env = mapOf("APP" to FakeDevices.APP_ID), appId = "com.example.other")
        }

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        assertThat(ran.result?.failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(ran.flowStarted.single().appId).isNull()
    }

    @Test
    fun `an options env value with an expression that does not evaluate fails the flow as a script failure`() {
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow) { it.copy(env = mapOf("BROKEN" to "\${notDefined.anywhere}")) }

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        assertThat(ran.result?.failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(ran.commandIds).isEmpty()
    }

    private companion object {
        const val GONE = "gone://now"
    }
}
