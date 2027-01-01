package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.Scripts
import org.junit.jupiter.api.Test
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

    private fun scope() = ScriptScope(env = emptyMap(), mentioningFile = object : MentioningFile {})

    private companion object {
        /** How long a case waits for something that should take no time. */
        const val WAIT_SECONDS = 10L

        /** Script text that says the script has started. The upload is refused, which the script ignores. */
        const val SAY_STARTED = """try { http.post("http://flows.invalid", {multipartForm: {f: {filePath: "started"}}}) } catch (refused) {}"""

        /** A list whose first item is read by the script's own code, which never returns. */
        const val NEVER_READ = """var list = []; Object.defineProperty(list, 0, {get() { $SAY_STARTED; while (true) {} }}); list"""
    }
}
