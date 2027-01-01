package maestro.flowexecutor.maestro2

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import maestro.DeviceUnreachableException
import maestro.MaestroException
import maestro.TreeNode
import maestro.device.AppCrashReport
import maestro.flowexecutor.conformance.Bundle
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.contract.id
import maestro.js.JsEvaluationException
import maestro.js.JsScriptError
import maestro.orchestra.error.FlowPathOutsideWorkspace
import maestro.orchestra.error.MediaFileNotFound
import maestro.orchestra.error.SyntaxError
import maestro.utils.network.XCUITestServerError
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.reflect.KClass

/** Which failure, code and verdict each thing Maestro 2 throws gives, and how a thrown failure ends an execution. */
class Maestro2FailureMappingTest {

    @TempDir
    lateinit var tempDir: Path

    private class Row(val thrown: Throwable, val failure: KClass<out Failure>, val code: String, val verdict: Verdict, val detail: String? = null)

    private val screen = TreeNode()

    private val rows = listOf(
        Row(MaestroException.AssertionFailure("no", screen, "look closer"), ExpectationFailed::class, "expectation_failed", Verdict.Failed, "look closer"),
        Row(MaestroException.ElementNotFound("no", screen, "not there"), ExpectationFailed::class, "expectation_failed", Verdict.Failed, "not there"),
        Row(MaestroException.UnableToLaunchApp("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.AppNotRunning("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(
            MaestroException.HideKeyboardFailure("no", debugMessage = "tap instead"),
            ExpectationFailed::class,
            "expectation_failed",
            Verdict.Failed,
            "tap instead",
        ),
        Row(MaestroException.UnableToCopyTextFromElement("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.DriverTimeout("no", debugMessage = "slow"), ExpectationFailed::class, "expectation_failed", Verdict.Failed, "slow"),
        Row(MaestroException.WebViewInspectionFailure("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.NoRootAccess("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.UnsupportedJavaVersion("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.MissingAppleTeamId("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.IOSDeviceDriverSetupException("no"), ExpectationFailed::class, "expectation_failed", Verdict.Failed),
        Row(MaestroException.AppCrash("no"), AppCrashed::class, "app_crashed", Verdict.Failed),
        Row(MaestroException.InvalidCommand("no"), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(MaestroException.InvalidNumericFieldValue("no"), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(MaestroException.DestinationIsNotWritable("no"), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(MaestroException.CloudApiKeyNotAvailable("no"), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(SyntaxError("no"), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(FlowPathOutsideWorkspace("no", "../x"), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(MediaFileNotFound("no", Paths.get("x.png")), FlowInvalid::class, "flow_invalid", Verdict.Failed),
        Row(JsEvaluationException(scriptError("no")), ScriptFailed::class, "script_threw", Verdict.Failed),
        Row(DeviceUnreachableException("tap", IOException("gone")), DeviceUnavailable::class, "device_unavailable", Verdict.Errored),
        Row(CancellationException("no"), Cancelled::class, "cancelled", Verdict.Cancelled),
        // What nothing expected is told apart by its class, which is the detail.
        Row(IllegalStateException("no"), InternalError::class, "internal_error", Verdict.Errored, "java.lang.IllegalStateException"),
        // Not an Exception: it extends Throwable.
        Row(
            XCUITestServerError.UnknownFailure("no"),
            InternalError::class,
            "internal_error",
            Verdict.Errored,
            "maestro.utils.network.XCUITestServerError.UnknownFailure",
        ),
    )

    @Test
    fun `each thing Maestro 2 throws gives its failure class, code, verdict and detail`() {
        for (row in rows) {
            val what = row.thrown::class.qualifiedName
            val failure = Failures().of(row.thrown)

            assertWithMessage("The failure class for $what").that(failure::class).isEqualTo(row.failure)
            assertWithMessage("The code for $what").that(failure.code).isEqualTo(row.code)
            assertWithMessage("The verdict for $what").that(Failures.verdictOf(failure)).isEqualTo(row.verdict)
            assertWithMessage("The detail for $what").that(failure.detail).isEqualTo(row.detail)
            assertWithMessage("The message for $what").that(failure.message).isNotEmpty()
        }
    }

    @Test
    fun `a failure's message is the exception's message`() {
        assertThat(Failures().of(MaestroException.UnableToLaunchApp("App com.example is not installed")).message)
            .isEqualTo("App com.example is not installed")
    }

    @Test
    fun `every code is one of the contract's, and the two with no Maestro 2 source are never given`() {
        val codes = rows.map { Failures().of(it.thrown).code }.toSet()

        assertThat(FailureCodes.all).containsAtLeastElementsIn(codes)
        assertThat(codes).containsNoneOf(FailureCodes.APP_UNRESPONSIVE, FailureCodes.SCRIPT_HTTP_UNREACHABLE)
    }

    /** So a new `MaestroException` gets a row here when it gets a branch in the mapping. */
    @Test
    fun `the table has a row for every MaestroException`() {
        fun leaves(type: KClass<out MaestroException>): List<KClass<out MaestroException>> =
            listOf(type).filterNot { it.isSealed } + type.sealedSubclasses.flatMap { leaves(it) }

        val covered = rows.map { it.thrown::class }.toSet()

        assertThat(leaves(MaestroException::class).filterNot { it in covered }).isEmpty()
    }

    @Test
    fun `the verdict follows the kind of failure, and no failure is a pass`() {
        assertThat(Failures.verdictOf(null)).isEqualTo(Verdict.Passed)
    }

    @Test
    fun `the same exception gives the same failure object`() {
        val failures = Failures()
        val thrown = MaestroException.UnableToLaunchApp("no")

        assertThat(failures.of(thrown)).isSameInstanceAs(failures.of(thrown))
    }

    @Test
    fun `an app crash carries the failure of the step it explains`() {
        val failures = Failures()
        val stepError = MaestroException.AssertionFailure("Element not found", screen, "debug")
        val crash = MaestroException.AppCrash("The app crashed").also { it.addSuppressed(stepError) }

        val failure = failures.of(crash) as AppCrashed

        assertThat(failure.stepFailure).isSameInstanceAs(failures.of(stepError))
        assertThat(failure.message).isEqualTo("The app crashed")
    }

    @Test
    fun `an app crash with no suppressed exception carries the step failure it is given`() {
        val stepFailure = ExpectationFailed("expectation_failed", "Element not found")

        val failure = Failures().of(MaestroException.AppCrash("The app crashed"), stepFailure) as AppCrashed

        assertThat(failure.stepFailure).isSameInstanceAs(stepFailure)
    }

    @Test
    fun `a flow whose app crashed ends Failed with an app crash that carries the failed step's failure`() {
        val workspace = TestWorkspace(tempDir)
        val crashing = object : FakeDevices.WaitingFakeDriver() {
            override fun findAppCrash(appId: String, sinceEpochMs: Long) = AppCrashReport("${FakeDevices.APP_ID} crashed: boom", "the stack")
        }
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - assertVisible: Not on the screen
            """,
        )

        val ran = Executions.execute(workspace, flow, FakeDevices.device(crashing))

        assertThat(ran.thrown).isNull()
        val result = checkNotNull(ran.result)
        assertThat(result.verdict).isEqualTo(Verdict.Failed)
        val crash = result.failure as AppCrashed
        assertThat(crash.code).isEqualTo("app_crashed")
        assertThat(crash.message).contains("boom")
        assertThat(crash.stepFailure).isSameInstanceAs(ran.failure("/commands/0"))
        assertThat(crash.stepFailure).isInstanceOf(ExpectationFailed::class.java)
    }

    @Test
    fun `a device that goes away ends the open step and the flow as Errored, and execute returns`() {
        val workspace = TestWorkspace(tempDir)
        val driver = FakeDevices.WaitingFakeDriver().apply {
            commandError = DeviceUnreachableException("backPress", IOException("gone"))
        }
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - runFlow:
                commands:
                  - back
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
        )

        val ran = Executions.execute(workspace, flow, FakeDevices.device(driver))

        assertThat(ran.thrown).isNull()
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Errored)
        val failure = ran.result?.failure
        assertThat(failure).isInstanceOf(DeviceUnavailable::class.java)
        assertThat(failure?.code).isEqualTo("device_unavailable")
        // Orchestra reports no end for the steps that were open, so the executor ends them, innermost first.
        assertThat(ran.commandIds).containsExactly("/commands/0", "/commands/0/subcommands/0").inOrder()
        assertThat(ran.stepsFinished.map { it.stepId }).containsExactly(1, 0).inOrder()
        assertThat(ran.stepsFinished.map { (it.outcome as StepOutcome.Failed).failure }.toSet()).containsExactly(failure)
    }

    @Test
    fun `something thrown that is not an Exception ends the flow as Errored with an internal error`() {
        val workspace = TestWorkspace(tempDir)
        val driver = FakeDevices.WaitingFakeDriver().apply {
            commandError = XCUITestServerError.UnknownFailure("the runner said no")
        }
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            """,
        )

        val ran = Executions.execute(workspace, flow, FakeDevices.device(driver))

        assertThat(ran.thrown).isNull()
        assertThat(ran.result?.verdict).isEqualTo(Verdict.Errored)
        assertThat(ran.result?.failure).isInstanceOf(InternalError::class.java)
        assertThat(ran.result?.failure).isSameInstanceAs(ran.failure("/commands/0"))
    }

    /**
     * What a timeout deep inside a driver call looks like: a `CancellationException` while nobody cancelled
     * the execution. `Orchestra` swallows one thrown by the flow's commands and returns a failed result, and
     * lets one thrown by an `onFlowComplete` hook through, before it has written the manifest.
     */
    @Test
    fun `a cancellation the caller did not ask for is an internal error, and execute returns`() {
        val workspace = TestWorkspace(tempDir)
        val inCommands = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - back
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "in-commands.yaml",
        )
        val inHook = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            onFlowComplete:
              - back
            ---
            - assertVisible: ${FakeDevices.VISIBLE_TEXT}
            """,
            relativePath = "in-hook.yaml",
        )

        for ((flow, waiting) in listOf(inCommands to "/commands/0", inHook to "/onFlowComplete/0")) {
            val driver = FakeDevices.WaitingFakeDriver().apply { commandError = CancellationException("timed out inside") }

            val ran = Executions.execute(workspace, flow, FakeDevices.device(driver))

            assertWithMessage(flow.id).that(ran.thrown).isNull()
            assertWithMessage(flow.id).that(ran.result?.verdict).isEqualTo(Verdict.Errored)
            assertWithMessage(flow.id).that(ran.result?.failure).isInstanceOf(InternalError::class.java)
            assertWithMessage(flow.id).that(ran.result?.failure?.message).isNotEmpty()
            assertWithMessage(flow.id).that(ran.commandIds.last()).isEqualTo(waiting)
            assertWithMessage(flow.id).that(ran.failure(waiting)).isSameInstanceAs(ran.result?.failure)
            assertWithMessage(flow.id).that(Bundle.readManifest(ran.outputDir)).isEqualTo(ran.result?.artifacts)
            assertWithMessage(flow.id).that(Bundle.listedFiles(ran.outputDir, ran.result!!.artifacts) + Bundle.MANIFEST)
                .isEqualTo(Bundle.filesIn(ran.outputDir))
        }
    }

    @Test
    fun `a script that throws ends the flow Failed with a script failure`() {
        val workspace = TestWorkspace(tempDir)
        val flow = workspace.flow(
            """
            appId: ${FakeDevices.APP_ID}
            ---
            - evalScript: ${'$'}{throw new Error('from the script')}
            """,
        )

        val ran = Executions.execute(workspace, flow)

        assertThat(ran.result?.verdict).isEqualTo(Verdict.Failed)
        val failure = ran.result?.failure
        assertThat(failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(failure?.code).isEqualTo("script_threw")
        assertThat(failure?.message).contains("from the script")
    }

    private fun scriptError(message: String) = JsScriptError(message, null, "Error", emptyList(), isHostException = false, isGuestException = true)
}
