package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A stop and a close, called on the engine itself while a script executes. The flow cases for a cancel and for
 * teardown (`CrashAndCancelTest`) go through the interpreter and put their own port over `close()`, so they do
 * not show what the engine does with a script that will not end.
 *
 * A script says it has started by asking to upload a file: the engine asks the read function, which counts a
 * latch down and refuses, and the script goes on from there. No server is needed for that.
 */
class StopAndCloseTest {

    private val started = CountDownLatch(1)

    @Test
    fun `a stop ends a script whose value never finishes being read`() = inAnEngine { scripts ->
        val outcome = onAnotherThread { scripts.evaluate(NEVER_READ, scope()) }
        awaitStarted()

        val stop = onAnotherThread { scripts.stop() }

        assertWithMessage("stop returned").that(ends(stop)).isTrue()
        assertStopped(outcome)
    }

    @Test
    fun `a close ends a script whose value never finishes being read`() {
        val scripts = engine()
        val outcome = onAnotherThread { scripts.evaluate(NEVER_READ, scope()) }
        awaitStarted()

        val close = onAnotherThread { scripts.close() }

        assertWithMessage("close returned").that(ends(close)).isTrue()
        assertStopped(outcome)
    }

    /**
     * A promise's job waits for the script that queued it to return, and a stopped script never does. The job
     * is not left for the next evaluation to execute.
     */
    @Test
    fun `a job a stopped script left queued does not execute in the next evaluation`() = inAnEngine { scripts ->
        val stopped = onAnotherThread {
            scripts.evaluate("Promise.resolve().then(() => { output.late = true }); $SAY_STARTED; while (true) {}", scope())
        }
        awaitStarted()
        scripts.stop()
        assertStopped(stopped)

        val next = scripts.evaluate("1 + 1", scope())
        val late = scripts.evaluate("typeof output.late", scope())

        assertThat(next).isEqualTo(ScriptOutcome.Returned(ScriptValue.Number(2.0), console = emptyList()))
        assertThat(late).isEqualTo(ScriptOutcome.Returned(ScriptValue.Text("undefined"), console = emptyList()))
    }

    @Test
    fun `a stop ends a request to a server that never answers`() = withSilentServer { server ->
        inAnEngine { scripts ->
            val outcome = onAnotherThread { scripts.evaluate("http.get(URL).status", scope(server)) }
            assertWithMessage("the request arrived").that(server.takeRequest(WAIT_SECONDS, TimeUnit.SECONDS)).isNotNull()

            val stop = onAnotherThread { scripts.stop() }

            assertWithMessage("stop returned").that(ends(stop)).isTrue()
            assertStopped(outcome)
        }
    }

    @Test
    fun `a close ends a request to a server that never answers`() = withSilentServer { server ->
        val scripts = engine()
        val outcome = onAnotherThread { scripts.evaluate("http.get(URL).status", scope(server)) }
        assertWithMessage("the request arrived").that(server.takeRequest(WAIT_SECONDS, TimeUnit.SECONDS)).isNotNull()

        val close = onAnotherThread { scripts.close() }

        assertWithMessage("close returned").that(ends(close)).isTrue()
        assertStopped(outcome)
    }

    @Test
    fun `a stop when no script is executing does nothing`() = inAnEngine { scripts ->
        scripts.stop()
        val first = scripts.evaluate("1 + 1", scope())
        scripts.stop()
        val second = scripts.evaluate("1 + 1", scope())

        val two = ScriptOutcome.Returned(ScriptValue.Number(2.0), console = emptyList())
        assertThat(listOf(first, second)).containsExactly(two, two)
    }

    @Test
    fun `closing twice is safe, on an engine that evaluated and on one that never did`() {
        val evaluated = engine()
        evaluated.evaluate("1 + 1", scope())
        evaluated.close()
        evaluated.close()

        val neverEvaluated = engine()
        neverEvaluated.close()
        neverEvaluated.close()
    }

    /** An engine lives as long as its execution. One that never evaluated would otherwise start a new engine nobody closes. */
    @Test
    fun `an evaluation after a close is refused`() {
        val scripts = engine()
        scripts.close()

        val thrown = assertThrows<IllegalStateException> { scripts.evaluate("1 + 1", scope()) }

        assertThat(thrown).hasMessageThat().contains("closed")
    }

    /**
     * The stop comes while the engine is still putting the request together: it is reading the file to upload,
     * and the read function does not return until the stop has reached it or has had two seconds to. The request
     * is then to a server that never answers, so only the stop can end it.
     */
    @Test
    fun `a stop that comes before a request is sent ends that request too`() = withSilentServer { server ->
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ ->
            started.countDown()
            runCatching { CountDownLatch(1).await(STOP_REACHES_SECONDS, TimeUnit.SECONDS) }
            "what the file holds".toByteArray()
        }
        try {
            val outcome = onAnotherThread { scripts.evaluate(UPLOAD, scope(server)) }
            awaitStarted()

            val stop = onAnotherThread { scripts.stop() }

            assertWithMessage("stop returned").that(ends(stop)).isTrue()
            assertStopped(outcome)
        } finally {
            onAnotherThread { scripts.close() }
        }
    }

    /**
     * The script is inside the read function, which ignores an interrupt until the case lets it go: nothing the
     * engine can do ends it. The stop gives up after its limit, and the evaluation ends as stopped once the read
     * function returns.
     */
    @Test
    fun `a stop does not wait without limit for a script it cannot end`() {
        val letGo = CountDownLatch(1)
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ ->
            started.countDown()
            while (runCatching { letGo.await() }.isFailure) Unit
            null
        }
        try {
            val outcome = onAnotherThread { scripts.evaluate(UPLOAD, scope()) }
            awaitStarted()

            val stop = onAnotherThread { scripts.stop() }

            assertWithMessage("stop returned").that(ends(stop)).isTrue()
            assertThat(outcome.isDone).isFalse()
            letGo.countDown()
            assertStopped(outcome)
        } finally {
            letGo.countDown()
            onAnotherThread { scripts.close() }
        }
    }

    /**
     * As the case above, and the read function then gives the file: the script goes on to send its request, to a
     * server that never answers, after the stop has given up. Nobody is left to end that request, so the engine
     * has to end it because a stop was asked for.
     */
    @Test
    fun `a request sent after a stop gave up is ended`() = withSilentServer { server ->
        val letGo = CountDownLatch(1)
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ ->
            started.countDown()
            while (runCatching { letGo.await() }.isFailure) Unit
            "what the file holds".toByteArray()
        }
        try {
            val outcome = onAnotherThread { scripts.evaluate(UPLOAD, scope(server)) }
            awaitStarted()
            val stop = onAnotherThread { scripts.stop() }
            assertWithMessage("stop returned").that(ends(stop)).isTrue()

            letGo.countDown()

            assertStopped(outcome)
        } finally {
            letGo.countDown()
            onAnotherThread { scripts.close() }
        }
    }

    /** The evaluation ended, as a script that failed and gave no value. */
    private fun assertStopped(outcome: CompletableFuture<ScriptOutcome>) {
        assertWithMessage("the evaluation ended").that(ends(outcome)).isTrue()
        assertThat(outcome.get()).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat((outcome.get() as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
    }

    private fun awaitStarted() = assertWithMessage("the script started").that(started.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue()

    /** Whether [work] ends in the time a case waits. One that ended by throwing has ended. */
    private fun ends(work: CompletableFuture<*>): Boolean =
        runCatching { work.get(WAIT_SECONDS, TimeUnit.SECONDS) }.exceptionOrNull() !is java.util.concurrent.TimeoutException

    /** Does [work] on a thread that does not keep the JVM alive, since a case that fails leaves it executing. */
    private fun <T> onAnotherThread(work: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        thread(isDaemon = true) { runCatching(work).fold(result::complete, result::completeExceptionally) }
        return result
    }

    /** The engine is closed on another thread and not waited for: a close that hangs is a case's to show, not every case's to hang on. */
    private fun inAnEngine(use: (Scripts) -> Unit) {
        val scripts = engine()
        try {
            use(scripts)
        } finally {
            onAnotherThread { scripts.close() }
        }
    }

    private fun engine(): Scripts = GraalScripts(proxy = null, platform = null) { _, _ ->
        started.countDown()
        null
    }

    /** A server that takes a request and never answers it. */
    private fun withSilentServer(use: (MockWebServer) -> Unit) = MockWebServer().use { server ->
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
        }
        use(server)
    }

    /** A scope whose variable `URL` is [server]'s address, or one no server has. */
    private fun scope(server: MockWebServer? = null) = ScriptScope(
        env = mapOf("URL" to (server?.url("/things")?.toString() ?: "http://flows.invalid/things")),
        mentioningFile = object : MentioningFile {},
    )

    private companion object {
        /** How long a case waits for something that should take no time. */
        const val WAIT_SECONDS = 10L

        /** Script text that says the script has started. The upload is refused, which the script ignores. */
        const val SAY_STARTED = """try { http.post("http://flows.invalid", {multipartForm: {f: {filePath: "started"}}}) } catch (refused) {}"""

        /** How long a read function waits for a stop to reach it before it goes on without one. */
        const val STOP_REACHES_SECONDS = 2L

        /** A script that uploads a file to the address in `URL`. */
        const val UPLOAD = """http.post(URL, {multipartForm: {data: {filePath: "data.txt"}}}).status"""

        /** A list whose first item is read by the script's own code, which never returns. */
        const val NEVER_READ = """var list = []; Object.defineProperty(list, 0, {get() { $SAY_STARTED; while (true) {} }}); list"""
    }
}
