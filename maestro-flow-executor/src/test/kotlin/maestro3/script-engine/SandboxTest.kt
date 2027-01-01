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
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/**
 * What a script cannot reach: files, Java classes, other scripts and modules, the process env and system
 * properties, and anything of a host object but the methods it is given.
 *
 * Each assertion tries a way that works when part of the sandbox is taken away, and each was seen to fail then:
 *
 * - with Java class lookup allowed: `Java type fails`, and the Java names among the globals not given;
 * - with every method of a host object allowed, not only the listed ones: `a host object's class is not reachable`;
 * - with both of those: `process env is not readable` and `a system property is not readable`. Either rule
 *   alone keeps them closed, and a script has no other way to them;
 * - with files readable: `importing a module fails` and `reading a file fails`;
 * - with the engine's own globals left in: `load fails`, and the rest of the globals not given.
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

    /**
     * The only way to the process env from JavaScript is a Java class. `process.env` is not tried: GraalJS has no
     * `process` as the engine configures it, so reading it fails with no sandbox at all.
     */
    @Test
    fun `process env is not readable`() = inAnEngineThatEvaluates { scripts ->
        assertRefused(scripts, """java.lang.System.getenv("PATH")""")
    }

    @Test
    fun `a system property is not readable`() = inAnEngineThatEvaluates { scripts ->
        assertRefused(scripts, """java.lang.System.getProperty("user.home")""")
    }

    /**
     * `http` is the one host object a script is given. Everything else it is given is a JavaScript value, which
     * has no class to reach whatever the engine allows.
     */
    @Test
    fun `a host object's class is not reachable`() = inAnEngineThatEvaluates { scripts ->
        // The object is there and its listed method is a function, so what is refused below is the rest of it.
        assertThat(scripts.evaluate("typeof http.get", scope())).isEqualTo(returned(ScriptValue.Text("function")))

        assertRefused(scripts, "http.getClass()")
        assertRefused(scripts, "http.hashCode()")
    }

    /**
     * In turn: what GraalJS gives a script to load and evaluate other code, to print past the console, and to
     * ask about the engine, and then the names it gives for Java's packages and classes when class lookup is
     * allowed. `console`, which a script is given, is the control: it is read the same way and is there.
     */
    @TestFactory
    fun `the globals that reach outside the script are not given`(): List<DynamicTest> {
        val notGiven = listOf("load", "loadWithNewGlobal", "print", "printErr", "Graal") +
            listOf("Java", "Packages", "java", "javafx", "javax", "com", "org", "edu")
        return notGiven.map { name ->
            DynamicTest.dynamicTest("$name is not given to a script") {
                inAnEngine { scripts ->
                    val kinds = scripts.evaluate("[typeof console, typeof $name]", scope())

                    val expected = listOf(ScriptValue.Text("object"), ScriptValue.Text("undefined"))
                    assertThat(kinds).isEqualTo(returned(ScriptValue.ListOf(expected)))
                }
            }
        }
    }

    /**
     * GraalJS reads its options from the JVM's system properties unless it is told not to. For the length of the
     * case the two properties that turn its shell globals on are set, from before the engine starts. `quit` ends
     * the engine for every later script, and `read` and `readbuffer` are the shell's way to a file.
     */
    @Test
    fun `the JVM's polyglot system properties do not change what a script is given`() {
        val settings = mapOf("polyglot.engine.AllowExperimentalOptions" to "true", "polyglot.js.shell" to "true")
        val before = settings.keys.associateWith { System.getProperty(it) }
        settings.forEach { (name, value) -> System.setProperty(name, value) }

        val kinds = try {
            GraalScripts(proxy = null, platform = null) { _, _ -> null }
                .use { it.evaluate("[typeof console, typeof quit, typeof read, typeof readbuffer]", scope()) }
        } finally {
            before.forEach { (name, value) -> if (value == null) System.clearProperty(name) else System.setProperty(name, value) }
        }

        val expected = listOf("object", "undefined", "undefined", "undefined").map { ScriptValue.Text(it) }
        assertThat(kinds).isEqualTo(returned(ScriptValue.ListOf(expected)))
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
