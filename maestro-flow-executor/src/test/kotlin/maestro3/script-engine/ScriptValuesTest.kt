package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_API_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * The script engine's JS API, called on the engine itself: the variables a script is given, `output`,
 * the `console`, and the parts of 2.x's API that are not built. `http` and `json` are in [HttpApiTest].
 *
 * What a script's result becomes in a field, a syntax error, a stop and a close are not here: they are the
 * engine's internals, and the cases that pin them execute a flow (`ExprTest`, `LoadTest`, `CrashAndCancelTest`).
 */
class ScriptValuesTest {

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

    /** The script that makes the global reads it back, so what is gone on the next call was there. */
    @Test
    fun `a global a script makes is gone on the next call`() = inAnEngine { scripts ->
        val made = scripts.evaluate("""globalThis.made = "here"; made""", scope())
        val next = scripts.evaluate("made", scope())

        assertThat(made).isEqualTo(returned(ScriptValue.Text("here")))
        assertThat(next).isEqualTo(returned(ScriptValue.Undefined))
    }

    /**
     * The last evaluation has no env: a built-in that was taken away with the env that had its name would be
     * missing there. `JSON` stands for the globals JavaScript itself has.
     */
    @Test
    fun `an env name that matches a built-in does not replace it`() = inAnEngine { scripts ->
        val builtIns = listOf("output", "json", "http", "maestro", "console", "JSON")
        val kinds = builtIns.joinToString(prefix = "[", postfix = "]") { "typeof $it" }

        val withEnv = scripts.evaluate(kinds, scope(env = builtIns.associateWith { "from env" }))
        val after = scripts.evaluate(kinds, scope())

        val expected = listOf("object", "function", "object", "object", "object", "object").map { ScriptValue.Text(it) }
        assertThat(withEnv).isEqualTo(returned(ScriptValue.ListOf(expected)))
        assertThat(after).isEqualTo(returned(ScriptValue.ListOf(expected)))
    }

    /** Sloppy JavaScript ignores a write to a frozen object and gives the text. Strict JavaScript throws. */
    @Test
    fun `a write that only strict mode refuses fails the script`() = inAnEngine { scripts ->
        val outcome = scripts.evaluate("""var frozen = Object.freeze({}); frozen.added = 1; "not refused"""", scope())

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat((outcome as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
    }

    /**
     * Strict mode alone would fail this script. It does not fail, here or in 2.x, because an undeclared name
     * reads as `undefined`: every name looks declared, so the assignment has something to write to.
     */
    @Test
    fun `an assignment to an undeclared name does not fail the script`() = inAnEngine { scripts ->
        val assigned = scripts.evaluate("count = 1; count + 1", scope())
        val next = scripts.evaluate("count", scope())

        assertThat(assigned).isEqualTo(returned(ScriptValue.Number(2.0)))
        assertThat(next).isEqualTo(returned(ScriptValue.Undefined))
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

    /**
     * The process's stderr is swapped for the length of the case, from before the engine starts, so anything the
     * engine writes to it is seen here whenever the engine takes the stream.
     */
    @Test
    fun `console error and console warn are returned with the call, not written to stderr`() {
        val processStderr = System.err
        val stderr = ByteArrayOutputStream()
        System.setErr(PrintStream(stderr, true))

        val printed = try {
            GraalScripts(proxy = null, platform = null) { _, _ -> null }.use { scripts ->
                scripts.run("""console.error("an error"); console.warn("a warning"); console.log("a log")""", scope())
            }
        } finally {
            System.setErr(processStderr)
        }

        assertThat(printed).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat(printed.console).containsExactly("an error", "a warning", "a log").inOrder()
        assertThat(stderr.toString(Charsets.UTF_8)).isEmpty()
    }

    /**
     * In turn: a list that is its own item, and one that is an item of its item. The last is not refused: the
     * same list twice in a list contains nothing of itself.
     */
    @Test
    fun `a value that contains itself fails the script`() = inAnEngine { scripts ->
        val itself = scripts.evaluate("var a = []; a.push(a); a", scope())
        val throughAnItem = scripts.evaluate("var a = [[]]; a[0].push(a); a", scope())
        val twice = scripts.evaluate("var b = [1]; [b, b]", scope())

        listOf(itself, throughAnItem).forEach { outcome ->
            assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
            assertThat((outcome as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
        }
        val one = ScriptValue.ListOf(listOf(ScriptValue.Number(1.0)))
        assertThat(twice).isEqualTo(returned(ScriptValue.ListOf(listOf(one, one))))
    }

    /** Reading a list's item can execute the script's own code: here the item is a getter, and it throws. */
    @Test
    fun `a list whose item throws when it is read fails the script`() = inAnEngine { scripts ->
        val script = """var list = []; Object.defineProperty(list, 0, {get() { throw new Error("no item") }}); list"""

        val outcome = scripts.evaluate(script, scope())

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        val failure = (outcome as ScriptOutcome.Threw).failure
        assertThat(failure.code).isEqualTo(SCRIPT_THREW)
        assertThat(failure.message).contains("no item")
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

    private fun inAnEngine(use: (Scripts) -> Unit) = GraalScripts(proxy = null, platform = null) { _, _ -> null }.use(use)

    private fun scope(env: Map<String, String> = emptyMap()) = ScriptScope(env, mentioningFile = object : MentioningFile {})

    private fun returned(value: ScriptValue) = ScriptOutcome.Returned(value, console = emptyList())
}
