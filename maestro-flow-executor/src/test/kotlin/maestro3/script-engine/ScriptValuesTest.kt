package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_API_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What a script's result comes back as, what a script can read from one call to the next, and how the engine
 * is checked, stopped and closed.
 */
class ScriptValuesTest {

    @Test
    fun `a string comes back as Text`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate(""""a"""", scope())).isEqualTo(returned(ScriptValue.Text("a")))
    }

    @Test
    fun `a number comes back as Number`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("1.5", scope())).isEqualTo(returned(ScriptValue.Number(1.5)))
    }

    @Test
    fun `a boolean comes back as Bool`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("true", scope())).isEqualTo(returned(ScriptValue.Bool(true)))
    }

    @Test
    fun `an array comes back as ListOf`() = inAnEngine { scripts ->
        val list = ScriptValue.ListOf(listOf(ScriptValue.Number(1.0), ScriptValue.Text("a")))

        assertThat(scripts.evaluate("""[1, "a"]""", scope())).isEqualTo(returned(list))
    }

    @Test
    fun `undefined comes back as Undefined`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("undefined", scope())).isEqualTo(returned(ScriptValue.Undefined))
    }

    @Test
    fun `null comes back as Null`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("null", scope())).isEqualTo(returned(ScriptValue.Null))
    }

    @Test
    fun `an object comes back as Other`() = inAnEngine { scripts ->
        val outcome = scripts.evaluate("({})", scope())

        assertThat(outcome).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat((outcome as ScriptOutcome.Returned).value).isInstanceOf(ScriptValue.Other::class.java)
    }

    @Test
    fun `an undeclared variable is undefined`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("NOPE", scope())).isEqualTo(returned(ScriptValue.Undefined))
    }

    @Test
    fun `env is visible as variables and gone on the next call`() = inAnEngine { scripts ->
        val withName = scripts.evaluate("NAME", scope(env = mapOf("NAME" to "Ann")))
        val without = scripts.evaluate("NAME", scope())

        assertThat(withName).isEqualTo(returned(ScriptValue.Text("Ann")))
        assertThat(without).isEqualTo(returned(ScriptValue.Undefined))
    }

    @Test
    fun `output survives from one call to the next`() = inAnEngine { scripts ->
        val set = scripts.run("""output.name = "Ann"""", scope())
        val read = scripts.evaluate("output.name", scope())

        assertThat(set).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat(read).isEqualTo(returned(ScriptValue.Text("Ann")))
    }

    @Test
    fun `console log is returned with the call`() = inAnEngine { scripts ->
        val printed = scripts.run("""console.log("one"); console.log("two")""", scope())
        val next = scripts.evaluate("1 + 1", scope())

        assertThat(printed).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat(printed.console).containsExactly("one", "two").inOrder()
        assertThat(next).isEqualTo(returned(ScriptValue.Number(2.0)))
    }

    @Test
    fun `faker says it is not built`() = inAnEngine { scripts ->
        val outcome = scripts.evaluate("faker.name().firstName()", scope())

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        val failure = (outcome as ScriptOutcome.Threw).failure
        assertThat(failure.code).isEqualTo(SCRIPT_API_NOT_BUILT)
        assertThat(failure.message).contains("faker")
    }

    @Test
    fun `relativePoint says it is not built`() = inAnEngine { scripts ->
        val outcome = scripts.evaluate("relativePoint(0.5, 0.5)", scope())

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        val failure = (outcome as ScriptOutcome.Threw).failure
        assertThat(failure.code).isEqualTo(SCRIPT_API_NOT_BUILT)
        assertThat(failure.message).contains("relativePoint")
    }

    @Test
    fun `syntaxError names the problem in 1 +`() = inAnEngine { scripts ->
        assertThat(scripts.syntaxError("1 +")).isNotEmpty()
    }

    /** A check that found nothing wrong with anything would pass this, so it is first seen to find a problem. */
    @Test
    fun `syntaxError is null for 1 + 1`() = inAnEngine { scripts ->
        assertWithMessage("the problem in `1 +`, before anything is found to parse").that(scripts.syntaxError("1 +")).isNotNull()

        assertThat(scripts.syntaxError("1 + 1")).isNull()
    }

    /**
     * The script is started on a thread of its own, and `stop()` is called from here again and again until the
     * script's call returns, so nothing depends on how long the script took to start. The test fails if it has
     * not returned in ten seconds.
     *
     * An engine that executes nothing would return at once and pass, so a script is first seen to execute.
     */
    @Test
    fun `stop ends a script that never returns`() = inAnEngine { scripts ->
        assertWithMessage("a script that returns, before one that does not")
            .that(scripts.run("output.ready = true", scope())).isInstanceOf(ScriptOutcome.Returned::class.java)
        val threads = Executors.newScheduledThreadPool(2) { task -> Thread(task).apply { isDaemon = true } }
        try {
            val spinning = threads.submit<ScriptOutcome> { scripts.run("while (true) {}", scope()) }
            val stopping = threads.scheduleAtFixedRate({ scripts.stop() }, STOP_EVERY_MS, STOP_EVERY_MS, TimeUnit.MILLISECONDS)

            val outcome = spinning.get(RETURNS_WITHIN_SECONDS, TimeUnit.SECONDS)

            stopping.cancel(false)
            assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        } finally {
            // No call of stop() is left in flight when the engine is closed.
            threads.shutdownNow()
            threads.awaitTermination(STOPPER_ENDS_WITHIN_SECONDS, TimeUnit.SECONDS)
        }
    }

    /** Closing an engine that never started would show nothing, so a script is first seen to execute. */
    @Test
    fun `close can be called twice`() {
        val scripts = newEngine()
        assertWithMessage("a plain expression, before the engine is closed")
            .that(scripts.evaluate("1 + 1", scope())).isEqualTo(returned(ScriptValue.Number(2.0)))

        scripts.close()
        scripts.close()
    }

    private fun inAnEngine(use: (Scripts) -> Unit) = newEngine().use(use)

    private fun newEngine(): Scripts = GraalScripts(proxy = null, platform = null) { _, _ -> null }

    private fun scope(env: Map<String, String> = emptyMap()) = ScriptScope(env, mentioningFile = object : MentioningFile {})

    private fun returned(value: ScriptValue) = ScriptOutcome.Returned(value, console = emptyList())

    private companion object {
        const val STOP_EVERY_MS = 50L
        const val RETURNS_WITHIN_SECONDS = 10L
        const val STOPPER_ENDS_WITHIN_SECONDS = 5L
    }
}
