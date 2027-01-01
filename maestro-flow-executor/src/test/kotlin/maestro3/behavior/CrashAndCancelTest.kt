package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.AppId
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import maestro.flowexecutor.contract.AppCrashed
import maestro.flowexecutor.contract.Cancelled
import maestro.flowexecutor.contract.DeviceUnavailable
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.APP_CRASHED
import maestro.flowexecutor.contract.FailureCodes.CANCELLED
import maestro.flowexecutor.contract.FailureCodes.DEVICE_UNAVAILABLE
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FlowFinished
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.APP_ID_MISSING
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_BLOCKED
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.TEARDOWN_TIMED_OUT
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.executor.ArtifactWriter
import maestro.flowexecutor.maestro3.interpreter.Caps
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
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

    /** The step's values are still being evaluated when the cancel lands, so the step has not started, and it does not. */
    @Test
    fun `a cancel while a step's values are evaluated starts no step`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{(() => { try { http.get(URL) } catch (e) {} while (true) {} })()}
        """
        val cancel = Cancel()

        val execution = MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    cancel.now()
                    return MockResponse().setResponseCode(200)
                }
            }

            execute(flow, env = mapOf("URL" to server.url("/").toString()), cancel = cancel)
        }

        assertThat(execution.events.filterIsInstance<StepStarted>()).isEmpty()
        assertThat(execution.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
    }

    /**
     * The server cancels the execution and never answers, so the script is waiting in its request when the
     * cancel lands. Interrupting the script's thread does not end a wait for bytes: the engine has to be told
     * to stop, which ends the request.
     */
    @Test
    fun `a cancel stops a script that waits for an answer that never comes`() {
        val flow = """
            appId: com.example
            ---
            - runScript: wait.js
        """
        val cancel = Cancel()

        val execution = MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    cancel.now()
                    return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                }
            }

            execute(flow, files = mapOf("wait.js" to "http.get(URL)"), env = mapOf("URL" to server.url("/").toString()), cancel = cancel)
        }

        assertThat(execution.steps).containsExactly(StepSummary("runScript wait.js", Failed, CANCELLED))
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
    }

    /** A device call that was interrupted can come back as a failure of the device. The caller cancelled: that is what the step says. */
    @Test
    fun `a step whose device call fails as the cancel lands is cancelled`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            StepOutcome.Failed(DeviceUnavailable(DEVICE_UNAVAILABLE, "the read was interrupted"))
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, CANCELLED))
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
    }

    /** The step was open when the cancel landed, so it is cancelled, though the device had done what it asked. */
    @Test
    fun `a step whose device call returns as the cancel lands is cancelled, and no step follows`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                commands:
                  - tapOn: A
                  - tapOn: B
            - tapOn: C
        """
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            StepOutcome.Passed
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.steps).containsExactly(
            StepSummary("runFlow (inline)", Failed, CANCELLED),
            StepSummary("""tapOn "A"""", Failed, CANCELLED),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
    }

    @Test
    fun `a crash check that hangs after a cancel is cut off, and the verdict stays cancelled`() {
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
        device.crashed = { awaitCancellation() }

        val execution = execute(flow, device, cancel = cancel, caps = Caps(crashCheckMs = 200))

        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
        assertThat(execution.manifest).isNotNull()
    }

    @Test
    fun `a throw in teardown after a cancel leaves the verdict cancelled`() {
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
        device.crashed = { error("boom") }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    /** The device's own timeout ends the hook's step, not the hook's cap: the step is an unexpected throw, as anywhere else. */
    @Test
    fun `a timeout thrown by the device in onFlowComplete is not the hook's cap`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice { step ->
            if (step == TapOnStep(element(text = "C"))) withTimeout(1) { awaitCancellation() }
            StepOutcome.Passed
        }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("""tapOn "C"""", Failed, INTERNAL_ERROR),
        ).inOrder()
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.rethrewCancellation).isFalse()
    }

    /** A failed first, and the crash came later, in the hook. An executor that only took the first failure would report A's. */
    @Test
    fun `a step that crashed decides the verdict over a failure that came before it`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - tapOn: C
            ---
            - tapOn: A
        """
        val device = FakeDevice(
            TapOnStep(element(text = "A")) to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")),
            TapOnStep(element(text = "C")) to StepOutcome.Failed(AppCrashed(APP_CRASHED, "the app crashed")),
        )

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND),
            StepSummary("""tapOn "C"""", Failed, APP_CRASHED),
        ).inOrder()
        assertThat(execution.failure).isEqualTo(AppCrashed(APP_CRASHED, "the app crashed"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /** A step that runs into a crash does not wait for the platform's report. The check after the flow does, so its crash is the one to keep. */
    @Test
    fun `the crash the check finds decides over the crash a step ran into`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val ranInto = AppCrashed(APP_CRASHED, "the app crashed")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(ranInto))
        device.crashed = { AppCrashed(APP_CRASHED, "crashed", detail = "the platform's report") }

        val execution = execute(flow, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, APP_CRASHED))
        assertThat(execution.failure).isEqualTo(AppCrashed(APP_CRASHED, "crashed", detail = "the platform's report", stepFailure = ranInto))
    }

    /** A flow whose header gives no app has no app to ask about. Stopping what was left open needs none. */
    @Test
    fun `a flow with no app to test still stops what was left open, and asks about no crash`() {
        val device = FakeDevice()

        val execution = execute("- tapOn: A", device, flowFile = { it.copy(text = "- tapOn: A") })

        assertThat(execution.failure?.code).isEqualTo(APP_ID_MISSING)
        assertThat(device.calls).containsExactly("stopOpen")
    }

    /** What the engine's close saw: the device's calls so far, and whether the artifacts had been finished. */
    @Test
    fun `the script engine is closed after the crash check and before the artifacts are finished`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val device = FakeDevice()
        val finishes = AtomicInteger()
        var callsAtClose = emptyList<String>()
        var finishesAtClose = -1

        val execution = execute(
            flow,
            device,
            ports = { built ->
                (built.artifacts as ArtifactWriter).beforeManifest { finishes.incrementAndGet() }
                built.copy(
                    scripts = ScriptsToldOfClose(built.scripts) {
                        if (finishesAtClose < 0) {
                            callsAtClose = device.calls
                            finishesAtClose = finishes.get()
                        }
                    },
                )
            },
        )

        assertThat(execution.verdict).isEqualTo(Verdict.Passed)
        assertThat(callsAtClose).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(finishesAtClose).isEqualTo(0)
        assertThat(finishes.get()).isEqualTo(1)
    }

    @Test
    fun `the script engine is closed when the flow does not load`() {
        val flow = """
            appId: com.example
            ---
            - explode
        """
        lateinit var scripts: CountingScripts

        val execution =
            execute(flow, ports = { it.copy(scripts = CountingScripts(it.scripts).also { counting -> scripts = counting }) })

        assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
        assertThat(scripts.closes).isAtLeast(1)
    }

    @Test
    fun `a script engine that throws when it is closed still gives a result, a manifest and FlowFinished`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution = execute(flow, ports = { it.copy(scripts = ScriptsToldOfClose(it.scripts) { error("boom") }) })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.returned).isNotNull()
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    /** The throw is inside the real artifact writer, from an action it does before the manifest. */
    @Test
    fun `a throw while the artifacts are finished still gives a result, a manifest and FlowFinished`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """

        val execution =
            execute(flow, ports = { it.also { built -> (built.artifacts as ArtifactWriter).beforeManifest { error("boom") } } })

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.returned?.artifacts).isEqualTo(execution.manifest)
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    /** The step's failure came first. The close is cut off at its cap and the finishing throws, and neither takes its place. */
    @Test
    fun `what goes wrong while the engine is closed and the artifacts are finished does not hide an earlier failure`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
        """
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))

        val execution = execute(
            flow,
            device,
            caps = Caps(closeScriptsMs = 200),
            ports = { built ->
                (built.artifacts as ArtifactWriter).beforeManifest { error("boom") }
                built.copy(scripts = ScriptsWhoseCloseHangs(built.scripts))
            },
        )

        assertThat(execution.failure).isEqualTo(notFound)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        assertThat(execution.manifest).isNotNull()
    }

    /** The caller's mistake, and no step is open where it is found: device-core refuses a blank app id by throwing. */
    @Test
    fun `a blank app id in the options is an InternalError, and execute does not throw`() {
        val execution =
            execute("- tapOn: A", flowFile = { it.copy(text = "- tapOn: A") }, options = { it.copy(appId = " ") })

        assertThat(execution.returned).isNotNull()
        assertThat(execution.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    /** The header is evaluated before any step is open, so a throw of the engine's there has no step to fail. */
    @Test
    fun `a throw from the script engine while the header is evaluated is an InternalError, and execute does not throw`() {
        val flow = """
            appId: com.example
            env:
              NAME: ${'$'}{1 + 1}
            ---
            - tapOn: A
        """

        val execution = execute(flow, ports = { it.copy(scripts = ScriptsWhoseEvaluateThrows(it.scripts)) })

        assertThat(execution.returned).isNotNull()
        assertThat(execution.steps).isEmpty()
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.manifest).isNotNull()
        assertThat(execution.events.lastOrNull()).isInstanceOf(FlowFinished::class.java)
    }

    /** The step's failure is at stage 3 and the throw at stage 5, so the step's is the first in lifecycle order. Stage 6 still runs. */
    @Test
    fun `a step failure decides over a throw from stopping what was left open, and the crash check is still made`() {
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))
        device.stopping = { error("boom") }

        val execution = execute(ONE_TAP, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Failed, ELEMENT_NOT_FOUND))
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.failure).isEqualTo(notFound)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a step failure decides over a throw from the crash check`() {
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))
        device.crashed = { error("boom") }

        val execution = execute(ONE_TAP, device)

        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.failure).isEqualTo(notFound)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /** The verdict is the one the step's failure decides, so a device that is gone stays `Errored` for that and not for the throw. */
    @Test
    fun `an unavailable device decides over a throw in teardown`() {
        val gone = DeviceUnavailable(DEVICE_UNAVAILABLE, "the device is gone")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(gone))
        device.stopping = { error("boom") }
        device.crashed = { error("boom") }

        val execution = execute(ONE_TAP, device)

        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.failure).isEqualTo(gone)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
    }

    @Test
    fun `a crash the check finds decides when stopping what was left open threw, and explains the step failure`() {
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))
        device.stopping = { error("boom") }
        device.crashed = { AppCrashed(APP_CRASHED, "crashed") }

        val execution = execute(ONE_TAP, device)

        assertThat(execution.failure).isEqualTo(AppCrashed(APP_CRASHED, "crashed", stepFailure = notFound))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a throw from stopping what was left open, with nothing failed before, is an InternalError, and the crash check is still made`() {
        val device = FakeDevice()
        device.stopping = { error("boom") }

        val execution = execute(ONE_TAP, device)

        assertThat(execution.steps).containsExactly(StepSummary("""tapOn "A"""", Passed))
        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.manifest).isNotNull()
    }

    @Test
    fun `a throw from stopping what was left open after a cancel leaves the verdict cancelled, and the crash check is still made`() {
        val cancel = Cancel()
        val device = FakeDevice {
            cancel.now()
            awaitCancellation()
        }
        device.stopping = { error("boom") }

        val execution = execute(ONE_TAP, device, cancel = cancel)

        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.rethrewCancellation).isTrue()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.failure).isInstanceOf(Cancelled::class.java)
    }

    @Test
    fun `a stop that is cut off at its cap does not hide an earlier failure`() {
        val notFound = ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")
        val device = FakeDevice(TapOnStep(element(text = "A")) to StepOutcome.Failed(notFound))
        device.stopping = { awaitCancellation() }

        val execution = execute(ONE_TAP, device, caps = Caps(stopOpenMs = 200))

        assertThat(device.calls).containsExactly("perform", "stopOpen", "crash").inOrder()
        assertThat(execution.failure).isEqualTo(notFound)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a crash the check finds decides over a stop that was cut off at its cap`() {
        val device = FakeDevice()
        device.stopping = { awaitCancellation() }
        device.crashed = { AppCrashed(APP_CRASHED, "crashed") }

        val execution = execute(ONE_TAP, device, caps = Caps(stopOpenMs = 200))

        assertThat(execution.failure).isEqualTo(AppCrashed(APP_CRASHED, "crashed"))
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    /** Stage 5 comes before stage 6, so the stop's failure is the first. Both are `teardown_timed_out`: the message says which. */
    @Test
    fun `when the stop and the crash check both fail, the stop's failure is the flow's`() {
        val cutOff = FakeDevice()
        cutOff.stopping = { awaitCancellation() }
        cutOff.crashed = { awaitCancellation() }
        val threw = FakeDevice()
        threw.stopping = { error("the stop broke") }
        threw.crashed = { error("the check broke") }

        val bothCutOff = execute(ONE_TAP, cutOff, caps = Caps(stopOpenMs = 200, crashCheckMs = 200))
        val bothThrew = execute(ONE_TAP, threw)

        assertThat(bothCutOff.failure?.code).isEqualTo(TEARDOWN_TIMED_OUT)
        assertThat(bothCutOff.failure?.message?.lowercase()).contains("stopping")
        assertThat(bothCutOff.failure?.message?.lowercase()).doesNotContain("crash")
        assertThat(bothThrew.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(bothThrew.failure?.message).contains("the stop broke")
    }

    /** Building the starting scope is where the throw is, and it is a stage like any other: what comes after it still runs. */
    @Test
    fun `a blank app id in the options still stops what was left open`() {
        val device = FakeDevice()

        val execution =
            execute("- tapOn: A", device, flowFile = { it.copy(text = "- tapOn: A") }, options = { it.copy(appId = " ") })

        assertThat(execution.failure?.code).isEqualTo(INTERNAL_ERROR)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(device.calls).containsExactly("stopOpen")
    }

    /** The cancel lands in the hook, which is stage 4. What comes out of the hook is a value, so stages 5 and 6 still run. */
    @Test
    fun `a cancel that lands in onFlowComplete still stops what was left open and asks about a crash`() {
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
            StepOutcome.Passed
        }

        val execution = execute(flow, device, cancel = cancel)

        assertThat(device.calls).containsExactly("perform", "perform", "stopOpen", "crash").inOrder()
        assertThat(execution.verdict).isEqualTo(Verdict.Cancelled)
        assertThat(execution.rethrewCancellation).isTrue()
    }

    /** The hook's one step never gets its values: the script in it spins until the cap cuts it off. No caller cancelled, so the step starts. */
    @Test
    fun `a hook's cap that lands while a step's values are evaluated starts the step as written and fails it as cut off`() {
        val flow = """
            appId: com.example
            onFlowComplete:
              - inputText: ${'$'}{(() => { while (true) {} })()}
            ---
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device, caps = Caps(onFlowCompleteMs = 200))

        assertThat(execution.steps).containsExactly(
            StepSummary("""tapOn "A"""", Passed),
            StepSummary("inputText ${'$'}{(() => { while (true) {} })()}", Failed, TEARDOWN_TIMED_OUT),
        ).inOrder()
        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(execution.rethrewCancellation).isFalse()
    }

    /** The script engine it is given, which tells [told] each time it is closed, before it closes. */
    private class ScriptsToldOfClose(private val real: Scripts, private val told: () -> Unit) : Scripts by real {
        override fun close() {
            told()
            real.close()
        }
    }

    /** The script engine it is given, except that evaluating a value throws what no script threw. */
    private class ScriptsWhoseEvaluateThrows(real: Scripts) : Scripts by real {
        override fun evaluate(source: String, scope: ScriptScope): ScriptOutcome = error("the engine broke")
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

/** A flow of one tap, for the cases that are about what comes after the flow's commands. */
private const val ONE_TAP = """
    appId: com.example
    ---
    - tapOn: A
"""
