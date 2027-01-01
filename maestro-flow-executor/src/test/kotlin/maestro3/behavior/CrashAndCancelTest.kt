package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.AppId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.FailureCodes.CANCELLED
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_BLOCKED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.TEARDOWN_TIMED_OUT
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.executor.ArtifactWriter
import maestro.flowexecutor.maestro3.interpreter.Caps
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * A crash, a cancel, and the end of an execution: what decides the verdict, which stages of teardown still
 * happen, and that each of them ends inside its cap.
 *
 * A case that cancels does it from the fake device's answer, so the step is in flight when the cancel lands.
 * A case about a cap sets that one cap to 200 ms and leaves the rest as they are.
 */
class CrashAndCancelTest {

    @Test
    fun `a crash during a step fails the flow as app_crashed`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(AppCrashed(APP_CRASHED, "the app crashed")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, APP_CRASHED))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(AppCrashed::class.java)
        assertThat(execution.failure?.code).isEqualTo(APP_CRASHED)
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `a crash found after the flow explains the step failure`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.crashed = { AppCrashed(APP_CRASHED, "crashed") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(execution.failure).isInstanceOf(AppCrashed::class.java)
        assertThat((execution.failure as AppCrashed).stepFailure)
            .isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
    }

    @Test
    fun `a crash with no failed step still fails the flow`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        device.crashed = { AppCrashed(APP_CRASHED, "crashed") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(AppCrashed::class.java)
        assertThat(execution.failure?.code).isEqualTo(APP_CRASHED)
        assertThat((execution.failure as AppCrashed).stepFailure).isNull()
    }

    @Test
    fun `the crash check asks once, about the top-level flow's app, after onFlowComplete`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - runFlow: sub.yaml
        """
        val subflow = """
            appId: com.sub
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("sub.yaml" to subflow))

        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(device.crashAskedAbout).containsExactly(AppId("com.example"))
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")), TapOnStep(element(text = "C"))).inOrder()
        assertThat(device.calls).containsExactly("perform", "perform", "stopOpen", "crash").inOrder()
    }

    @Test
    fun `what the flow left open is stopped after a failure too`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(device.calls.filter { it == "stopOpen" || it == "crash" }).containsExactly("stopOpen", "crash").inOrder()
    }

    @Test
    fun `the script engine is closed after a failure`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        lateinit var scripts: CountingScripts

        val execution = execute(
            flow,
            device,
            ports = { it.copy(scripts = CountingScripts(it.scripts).also { counting -> scripts = counting }) },
        )

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        // Closing twice is safe, and the design does not say the engine is closed exactly once.
        assertThat(scripts.closes).isAtLeast(1)
    }

    @Test
    fun `the script engine is closed after a cancel`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }
        lateinit var scripts: CountingScripts

        val execution = execute(
            flow,
            device,
            cancel = cancel,
            ports = { it.copy(scripts = CountingScripts(it.scripts).also { counting -> scripts = counting }) },
        )

        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(scripts.closes).isAtLeast(1)
    }

    @Test
    fun `cancel finishes every open step as cancelled and execute rethrows`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow (inline)", Failed, CANCELLED),
            StepSummary("""tapOn "A"""", Failed, CANCELLED),
        ).inOrder()
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat((execution.events.lastOrNull() as FlowFinished).result.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
    }

    @Test
    fun `after a cancel onFlowComplete does not execute and no step starts`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
            - tapOn: B
        """
        val cancel = Cancel()
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "A"))) {
                cancel.now()
                awaitCancellation()
            }
            StepOutcome.Passed
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, CANCELLED))
        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.description }).containsExactly("""tapOn "A"""")
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `after a cancel the rest of teardown runs and the manifest is written`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
            - tapOn: B
        """
        val cancel = Cancel()
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "A"))) {
                cancel.now()
                awaitCancellation()
            }
            StepOutcome.Passed
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.manifest).isNotNull()
    }

    /**
     * The script asks a local server for a page and then never returns. The server cancels the execution while
     * it handles the request, so the cancel lands when the script is known to be running: the engine has to be
     * told to stop, or the step never ends.
     */
    @Test
    fun `a cancel stops a script that never returns`() {
        val flow = """
            appId: com.example
            ---
            - runScript: spin.js
        """
        val cancel = Cancel()

        val execution = MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    cancel.now()
                    return MockResponse().setResponseCode(200)
                }
            }

            execute(
                flow,
                files = mapOf("spin.js" to "http.get(URL); while (true) {}"),
                env = mapOf("URL" to server.url("/").toString()),
                cancel = cancel,
            ).also { assertThat(server.requestCount).isEqualTo(1) }
        }

        assertThat(execution.steps).containsExactly(StepSummary("runScript spin.js", Failed, CANCELLED))
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
    }

    /**
     * The same for a script written in a value, and the script catches what its cancelled request throws before
     * it goes round its loop, so the request failing is not what ends it.
     */
    @Test
    fun `a cancel stops a script in a value that never returns`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{(() => { try { http.get(URL) } catch (e) {} while (true) {} })()}
        """
        val cancel = Cancel()
        val device = FakeDevice()

        val execution = MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    cancel.now()
                    return MockResponse().setResponseCode(200)
                }
            }

            execute(flow, device, env = mapOf("URL" to server.url("/").toString()), cancel = cancel)
                .also { assertThat(server.requestCount).isEqualTo(1) }
        }

        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(device.steps).isEmpty()
    }

    /** `optional` absorbs an expectation that failed. A cancel is not one: the step is `Failed`, not `Warned`. */
    @Test
    fun `an optional step in flight at a cancel is cancelled, not warned`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: true
            - tapOn: B
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("tapOn")
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to CANCELLED)
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
    }

    /** A cancel does not take the caps off what comes after it, and the cap that is hit does not take the verdict. */
    @Test
    fun `stopping what the flow left open is capped after a cancel too`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }
        device.stopping = { awaitCancellation() }

        val execution = execute(flow, device, cancel = cancel, caps = Caps(stopOpenMs = 200))

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, CANCELLED))
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat(execution.manifest).isNotNull()
    }

    @Test
    fun `a hook cut off at its cap is an InternalError, not a cancel`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "C"))) awaitCancellation()
            StepOutcome.Passed
        }

        val execution = execute(flow, device, caps = Caps(onFlowCompleteMs = 200))

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "C"""", Failed, TEARDOWN_TIMED_OUT),
        ).inOrder()
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(TEARDOWN_TIMED_OUT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.rethrewCancellation).isFalse()
        assertThat(device.calls).contains("crash")
    }

    @Test
    fun `a timeout thrown by the device is not a cancel`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - tapOn: B
        """
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "A"))) withTimeout(1) { awaitCancellation() }
            StepOutcome.Passed
        }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, INTERNAL_ERROR))
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.rethrewCancellation).isFalse()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
    }

    @Test
    fun `a crash check that hangs is cut off at its cap`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        device.crashed = { awaitCancellation() }

        val execution = execute(flow, device, caps = Caps(crashCheckMs = 200))

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(TEARDOWN_TIMED_OUT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.manifest).isNotNull()
    }

    @Test
    fun `stopping what the flow left open is capped`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        device.stopping = { awaitCancellation() }

        val execution = execute(flow, device, caps = Caps(stopOpenMs = 200))

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(TEARDOWN_TIMED_OUT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
    }

    @Test
    fun `closing the script engine is capped`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        lateinit var scripts: ScriptsWhoseCloseHangs

        val execution = execute(
            flow,
            caps = Caps(closeScriptsMs = 200),
            ports = { it.copy(scripts = ScriptsWhoseCloseHangs(it.scripts).also { hanging -> scripts = hanging }) },
        )

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(scripts.closes).isAtLeast(1)
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(TEARDOWN_TIMED_OUT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.manifest).isNotNull()
    }

    /**
     * The hang is inside the real artifact writer: an action it does before the manifest never returns. So the
     * writer's own finishing is what the cap cuts off, and the manifest has to be written all the same.
     */
    @Test
    fun `finishing the artifacts is capped`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val reached = AtomicInteger()
        val neverDone: suspend () -> Unit = {
            reached.incrementAndGet()
            awaitCancellation()
        }

        val execution = execute(
            flow,
            caps = Caps(finishArtifactsMs = 200),
            ports = { it.also { built -> (built.artifacts as ArtifactWriter).beforeManifest(neverDone) } },
        )

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(reached.get()).isAtLeast(1)
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(TEARDOWN_TIMED_OUT)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.returned?.artifacts).isEqualTo(execution.manifest)
    }

    @Test
    fun `a cap that is hit does not hide an earlier failure`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.crashed = { awaitCancellation() }

        val execution = execute(flow, device, caps = Caps(crashCheckMs = 200))

        assertThat(device.calls).contains("crash")
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a throw where no step is open still gives a result, a manifest and FlowFinished`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        device.crashed = { error("boom") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.returned).isNotNull()
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    @Test
    fun `a cancel decides the verdict over a crash`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }
        device.crashed = { AppCrashed(APP_CRASHED, "crashed") }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(device.calls).contains("crash")
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
    }

    /**
     * A failed first, and the cancel lands later, while the hook's step is in flight. An executor that only took
     * the first failure in lifecycle order would report A's.
     */
    @Test
    fun `a cancel decides the verdict over a failure that came before it`() {
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")

        val execution = cancelledInOnFlowCompleteAfter(StepOutcome.Failed(notFound))

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "C"""", Failed, CANCELLED),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
        assertThat(execution.rethrewCancellation).isTrue()
    }

    @Test
    fun `a cancel decides the verdict over a crash that came before it`() {
        val execution = cancelledInOnFlowCompleteAfter(StepOutcome.Failed(AppCrashed(APP_CRASHED, "the app crashed")))

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Failed, APP_CRASHED),
            StepSummary("""tapOn "C"""", Failed, CANCELLED),
        ).inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
        assertThat(execution.rethrewCancellation).isTrue()
    }

    @Test
    fun `a crash decides the verdict over a step failure`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
        )
        device.crashed = { AppCrashed(APP_CRASHED, "crashed") }

        val execution = execute(flow, device)

        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.failure).isInstanceOf(AppCrashed::class.java)
        assertThat(execution.failure?.code).isEqualTo(APP_CRASHED)
    }

    @Test
    fun `the first of two failures decides the verdict`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
            TapOnStep(element(text = "C")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_BLOCKED, "something is in the way")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "C"""", Failed, ELEMENT_BLOCKED),
        ).inOrder()
        assertThat(execution.failure).isEqualTo(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /**
     * Executes a flow whose one command, `tapOn: A`, ends as [outcomeOfA], and whose `onFlowComplete` step is in
     * flight when the caller cancels. The hook has started by then, so the cancel stops no step from starting.
     */
    private fun cancelledInOnFlowCompleteAfter(outcomeOfA: StepOutcome): Execution {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "C"))) {
                cancel.now()
                awaitCancellation()
            }
            outcomeOfA
        }

        return execute(flow, device, cancel = cancel)
    }
}
