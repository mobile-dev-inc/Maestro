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
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.Engine
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.random.Random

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

    /** A close has a GraalJS engine to close only when something started one, and the second close has none. */
    @Test
    fun `closing twice is safe, on an engine that evaluated and on one that never did`() {
        val evaluated = engine()
        evaluated.evaluate("1 + 1", scope())
        evaluated.close()
        evaluated.close()

        val neverEvaluated = engine()
        neverEvaluated.close()
        neverEvaluated.close()

        assertWithMessage("the GraalJS engine of the one that evaluated is closed").that(graalEngineIsClosed(evaluated)).isTrue()
        assertWithMessage("the GraalJS engine the one that never evaluated started").that(graalEngineIsClosed(neverEvaluated)).isNull()
    }

    /** An engine lives as long as its execution. One that never evaluated would otherwise start a new engine nobody closes. */
    @Test
    fun `an evaluation after a close is refused`() {
        val scripts = engine()
        scripts.close()

        assertThrows<IllegalStateException> { scripts.evaluate("1 + 1", scope()) }
        assertWithMessage("the GraalJS engine the refused evaluation started").that(graalEngineIsClosed(scripts)).isNull()
    }

    /**
     * A syntax check has a JavaScript world on the engine for as long as it parses, and GraalJS refuses to close
     * an engine a world of which is in use. The text is long, so the check is still parsing when the close
     * returns; it parses, so a check the close had cut off would come back as a syntax error.
     */
    @Test
    fun `a close while a syntax check is parsing does not throw, and the engine is closed once the check ends`() {
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ -> null }
        val check = CompletableFuture<Result<String?>>()
        val checking = thread(isDaemon = true) { check.complete(runCatching { scripts.syntaxError(LONG_TO_PARSE) }) }
        fun parsing() = checking.stackTrace.any { it.className == Context::class.java.name && it.methodName == "parse" }
        while (checking.isAlive && !parsing()) Thread.onSpinWait()

        val close = runCatching { scripts.close() }
        val parsingWhenClosed = !check.isDone

        assertWithMessage("what the close threw").that(close.exceptionOrNull()).isNull()
        assertWithMessage("the check was still parsing when the close returned").that(parsingWhenClosed).isTrue()
        assertWithMessage("the check ended").that(ends(check)).isTrue()
        assertWithMessage("what the check threw").that(check.get().exceptionOrNull()).isNull()
        assertWithMessage("the syntax error of text that parses").that(check.get().getOrNull()).isNull()
        assertWithMessage("the GraalJS engine is closed").that(graalEngineIsClosed(scripts)).isTrue()
        assertThrows<IllegalStateException> { scripts.syntaxError("1 + 1") }
    }

    /**
     * The stop comes while the engine is still putting the request together: it is reading the file to upload,
     * and the read function does not return until the stop has reached it, as an interrupt. The case says so
     * when none reached it in the time a case waits, since it would then hold nothing about a stop that came
     * first. The request is then to a server that never answers, so only the stop can end it.
     */
    @Test
    fun `a stop that comes before a request is sent ends that request too`() = withSilentServer { server ->
        val stopReachedTheRead = CompletableFuture<Boolean>()
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ ->
            started.countDown()
            stopReachedTheRead.complete(runCatching { CountDownLatch(1).await(WAIT_SECONDS, TimeUnit.SECONDS) }.isFailure)
            "what the file holds".toByteArray()
        }
        try {
            val outcome = onAnotherThread { scripts.evaluate(UPLOAD, scope(server)) }
            awaitStarted()

            val stop = onAnotherThread { scripts.stop() }

            assertWithMessage("stop returned").that(ends(stop)).isTrue()
            assertWithMessage("the stop reached the read function before the request was sent").that(stopReachedTheRead.get()).isTrue()
            assertStopped(outcome)
        } finally {
            onAnotherThread { scripts.close() }
        }
    }

    /**
     * The script is inside the read function, which ignores an interrupt until the case lets it go: nothing the
     * engine can do ends it. The stop gives up after its limit, and the evaluation ends as stopped once the read
     * function returns.
     *
     * GraalJS interrupts the thread to reach a script that is in host code, and does not take the interrupt back
     * when its stop gave up. The read function here puts back the interrupt it waited through, so it is still
     * there when the script ends. The thread is the caller's, and it goes on to other work after the evaluation.
     */
    @Test
    fun `a stop does not wait without limit for a script it cannot end`() {
        val letGo = CountDownLatch(1)
        val scripts = GraalScripts(proxy = null, platform = null) { _, _ ->
            started.countDown()
            var interrupted = false
            while (runCatching { letGo.await() }.isFailure) interrupted = true
            // It could not stop for the interrupt, so it leaves it as it found it, as such code should.
            if (interrupted) Thread.currentThread().interrupt()
            null
        }
        try {
            val interruptedAfter = CompletableFuture<Boolean>()
            val outcome = onAnotherThread {
                scripts.evaluate(UPLOAD, scope()).also { interruptedAfter.complete(Thread.currentThread().isInterrupted) }
            }
            awaitStarted()

            val stop = onAnotherThread { scripts.stop() }

            assertWithMessage("stop returned").that(ends(stop)).isTrue()
            assertThat(outcome.isDone).isFalse()
            letGo.countDown()
            assertStopped(outcome)
            assertWithMessage("the evaluating thread is left interrupted").that(interruptedAfter.get()).isFalse()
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

    /**
     * A stop can come at any moment of an evaluation: before the engine has a world for it, while the world is
     * being set up, while the script executes, and after it ended. Nobody can place a stop at one of those, so
     * the case evaluates [RACES] times and stops each once, from another thread, after a wait of a length drawn
     * from a fixed seed, between none and about as long as an evaluation takes.
     *
     * Each evaluation ends as its script's value or as stopped. None leaves `evaluate` as a throw.
     */
    @Test
    fun `a stop at any moment of an evaluation does not make it throw`() = inAnEngine { scripts ->
        scripts.evaluate("1 + 1", scope())
        val waits = Random(RACE_SEED)
        val asked = AtomicInteger(0)
        val stopped = AtomicInteger(0)
        val stopper = thread(isDaemon = true) {
            for (round in 1..RACES) {
                val wait = waits.nextLong(LONGEST_RACE_WAIT_NANOS)
                while (asked.get() < round) Thread.onSpinWait()
                val from = System.nanoTime()
                while (System.nanoTime() - from < wait) Thread.onSpinWait()
                scripts.stop()
                stopped.set(round)
            }
        }

        val threw = mutableListOf<Throwable>()
        val neither = mutableListOf<ScriptOutcome>()
        for (round in 1..RACES) {
            asked.set(round)
            runCatching { scripts.evaluate("1 + 1", scope()) }.fold(
                onSuccess = { outcome -> if (outcome != TWO && (outcome as? ScriptOutcome.Threw)?.failure?.code != SCRIPT_THREW) neither += outcome },
                onFailure = { threw += it },
            )
            // The round's stop has returned before the next evaluation begins, so it is never that one it stops.
            while (stopped.get() < round) Thread.onSpinWait()
        }
        stopper.join()

        assertWithMessage("evaluations that threw, of $RACES").that(threw.map { "$it" }).isEmpty()
        assertWithMessage("evaluations that ended as neither a value nor stopped").that(neither).isEmpty()
    }

    /** The evaluation ended, as a script that failed and gave no value. */
    private fun assertStopped(outcome: CompletableFuture<ScriptOutcome>) {
        assertWithMessage("the evaluation ended").that(ends(outcome)).isTrue()
        assertThat(outcome.get()).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat((outcome.get() as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
    }

    /**
     * Whether the GraalJS engine [scripts] started is closed, or null when it started none. Nothing the port
     * gives tells a closed GraalJS engine from one that was left open, which nobody would notice until a worker
     * had leaked enough of them, so this reads the engine out of its private field.
     */
    private fun graalEngineIsClosed(scripts: GraalScripts): Boolean? {
        val field = GraalScripts::class.java.getDeclaredField("engine").apply { isAccessible = true }
        val engine = field.get(scripts) as Lazy<*>
        if (!engine.isInitialized()) return null
        // A closed engine refuses to be asked anything.
        return runCatching { (engine.value as Engine).languages }.exceptionOrNull() is IllegalStateException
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

    private fun engine(): GraalScripts = GraalScripts(proxy = null, platform = null) { _, _ ->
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

        /** How many evaluations are each stopped at a moment of its own. */
        const val RACES = 8000

        /** The seed of the waits before each stop, so every execution of the case draws the same ones. */
        const val RACE_SEED = 20

        /** The longest a stop waits after its evaluation was asked for, which is about what an evaluation takes. */
        const val LONGEST_RACE_WAIT_NANOS = 300_000L

        val TWO = ScriptOutcome.Returned(ScriptValue.Number(2.0), console = emptyList())

        /**
         * Text that parses and takes the engine long enough to parse, about 150 ms, that a close comes while it
         * does. Longer statements, 400,000 of them, were more than the test JVM has the memory to parse.
         */
        val LONG_TO_PARSE = "1 + 1;\n".repeat(200_000)

        /** Script text that says the script has started. The upload is refused, which the script ignores. */
        const val SAY_STARTED = """try { http.post("http://flows.invalid", {multipartForm: {f: {filePath: "started"}}}) } catch (refused) {}"""

        /** A script that uploads a file to the address in `URL`. */
        const val UPLOAD = """http.post(URL, {multipartForm: {data: {filePath: "data.txt"}}}).status"""

        /** A list whose first item is read by the script's own code, which never returns. */
        const val NEVER_READ = """var list = []; Object.defineProperty(list, 0, {get() { $SAY_STARTED; while (true) {} }}); list"""
    }
}
