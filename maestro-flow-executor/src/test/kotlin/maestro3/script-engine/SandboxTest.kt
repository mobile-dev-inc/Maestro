package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.maestro3.behavior.inWorkspace
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import org.junit.jupiter.api.Test

/**
 * What a script cannot reach: files, Java classes, other scripts and modules, the process env and system
 * properties, and anything of a host object but the methods it is given.
 *
 * Each case tries a way that works when the engine is not sandboxed, so it fails if the sandbox is taken away.
 *
 * A case about something refused first shows, on the same engine, that a plain expression evaluates. An engine
 * that refused everything would otherwise pass it.
 */
class SandboxTest {

    @Test
    fun `Java type fails`() = inAnEngineThatEvaluates { scripts ->
        assertRefused(scripts, """Java.type("java.lang.System")""")
        assertRefused(scripts, """Java.type("java.io.File")""")
    }

    @Test
    fun `load fails`() = inWorkspace(mapOf("other.js" to "output.loaded = true")) { root ->
        inAnEngineThatEvaluates { scripts ->
            assertRefused(scripts, """load("${root.resolve("other.js")}")""")
            assertRefused(scripts, """load({script: "output.loaded = true", name: "inline.js"})""")

            assertThat(scripts.evaluate("output.loaded", scope())).isEqualTo(returned(ScriptValue.Undefined))
        }
    }

    /**
     * `import()` is how a script loads a module in this engine. `require` is not tried: GraalJS has no such
     * function as the engine configures it, so a call to it would fail with no sandbox at all.
     *
     * An import ends after the script that asked for it has returned, so the script leaves what happened in
     * `output` and the next script reads it. The promise that is not an import shows that such an ending is
     * reached at all.
     */
    @Test
    fun `importing a module fails`() = inWorkspace(mapOf("module.mjs" to "output.loaded = true; export const name = 'a module'")) { root ->
        inAnEngineThatEvaluates { scripts ->
            val import = """
                Promise.resolve().then(() => { output.promiseEnded = true })
                import("${root.resolve("module.mjs")}").then((module) => { output.imported = module.name }, () => { output.refused = true })
            """.trimIndent()

            scripts.run(import, scope())

            val left = scripts.evaluate("[output.promiseEnded, output.refused, output.imported, output.loaded]", scope())
            val expected =
                listOf(ScriptValue.Bool(true), ScriptValue.Bool(true), ScriptValue.Undefined, ScriptValue.Undefined)
            assertThat(left).isEqualTo(returned(ScriptValue.ListOf(expected)))
        }
    }

    /**
     * The way to a file's text that is there when the engine may read files is an import of it: the file is not
     * JavaScript, and the syntax error says what its line holds. `read` and `readbuffer` are not tried: GraalJS
     * has no such functions as the engine configures it, so a call to either would fail with no sandbox at all.
     */
    @Test
    fun `reading a file fails`() = inWorkspace(mapOf("secret.txt" to SECRET)) { root ->
        inAnEngineThatEvaluates { scripts ->
            val import = """import("${root.resolve("secret.txt")}").then(() => { output.said = "imported" }, (error) => { output.said = String(error) })"""

            scripts.run(import, scope())

            val said = scripts.evaluate("output.said", scope())
            assertThat(said).isInstanceOf(ScriptOutcome.Returned::class.java)
            val text = (said as ScriptOutcome.Returned).value
            assertThat(text).isInstanceOf(ScriptValue.Text::class.java)
            assertThat((text as ScriptValue.Text).value).doesNotContain(SECRET)
        }
    }

    @Test
    fun `process env is not readable`() = inAnEngineThatEvaluates { scripts ->
        assertRefused(scripts, "process.env.PATH")
        assertRefused(scripts, """java.lang.System.getenv("PATH")""")
    }

    @Test
    fun `a system property is not readable`() = inAnEngineThatEvaluates { scripts ->
        assertRefused(scripts, """java.lang.System.getProperty("user.home")""")
        assertRefused(scripts, """Java.type("java.lang.System").getProperty("user.home")""")
    }

    @Test
    fun `a host object's class is not reachable`() = inAnEngineThatEvaluates { scripts ->
        // The object is there and its listed method is a function, so what is refused below is the rest of it.
        assertThat(scripts.evaluate("typeof http.get", scope())).isEqualTo(returned(ScriptValue.Text("function")))
        assertRefused(scripts, "http.getClass().forName('java.lang.System')")

        // Every other name the engine gives a script is held to the same: it is there, and it is not a way to Java.
        listOf("http", "maestro", "console", "output", "json").forEach { given ->
            assertWithMessage(given).that(scripts.evaluate("typeof $given !== 'undefined'", scope()))
                .isEqualTo(returned(ScriptValue.Bool(true)))
            assertRefused(scripts, "$given.getClass()")
            assertRefused(scripts, "$given.hashCode()")
        }
    }

    @Test
    fun `a plain expression still evaluates`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("1 + 1", scope())).isEqualTo(returned(ScriptValue.Number(2.0)))
    }

    /** The script threw, as a script's own error, and gave no value. */
    private fun assertRefused(scripts: Scripts, script: String) {
        val outcome = scripts.evaluate(script, scope())

        assertWithMessage(script).that(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertWithMessage(script).that((outcome as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
    }

    /** An engine that has been seen to evaluate a plain expression, which is the control for what [use] shows refused. */
    private fun inAnEngineThatEvaluates(use: (Scripts) -> Unit) = inAnEngine { scripts ->
        assertWithMessage("a plain expression, before anything is refused")
            .that(scripts.evaluate("1 + 1", scope())).isEqualTo(returned(ScriptValue.Number(2.0)))
        use(scripts)
    }

    private fun inAnEngine(use: (Scripts) -> Unit) = GraalScripts(proxy = null, platform = null) { _, _ -> null }.use(use)

    private fun scope() = ScriptScope(env = emptyMap(), mentioningFile = object : MentioningFile {})

    private fun returned(value: ScriptValue) = ScriptOutcome.Returned(value, console = emptyList())

    private companion object {
        const val SECRET = "what the file holds"
    }
}
