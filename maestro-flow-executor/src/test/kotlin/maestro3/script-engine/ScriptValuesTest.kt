package maestro.flowexecutor.maestro3.scriptengine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_API_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * The script engine's JS API, called on the engine itself: the variables a script is given, `output`, the
 * `console`, `maestro`, the parts of 2.x's API that are not built, and how a script's value is read. `http` and
 * `json` are in [HttpApiTest].
 *
 * What ends an evaluation other than the script is in [StopAndCloseTest], and which throws are the script's in
 * [ScriptFailuresTest]. What a script's value becomes in a field is the evaluator's, and its cases execute a
 * flow (`ExprTest`).
 */
class ScriptValuesTest {

    @Test
    fun `an undeclared variable is undefined`() = inAnEngine { scripts ->
        assertThat(scripts.evaluate("NOPE", scope())).isEqualTo(returned(ScriptValue.Undefined))
    }

    @Test
    fun `env is visible as variables and gone on the next evaluation`() = inAnEngine { scripts ->
        val withName = scripts.evaluate("NAME", scope(env = mapOf("NAME" to "Ann")))
        val without = scripts.evaluate("NAME", scope())

        assertThat(withName).isEqualTo(returned(ScriptValue.Text("Ann")))
        assertThat(without).isEqualTo(returned(ScriptValue.Undefined))
    }

    /** The script that makes the global reads it back, so what is gone on the next evaluation was there. */
    @Test
    fun `a global a script makes is gone on the next evaluation`() = inAnEngine { scripts ->
        val made = scripts.evaluate("""globalThis.made = "here"; made""", scope())
        val next = scripts.evaluate("made", scope())

        assertThat(made).isEqualTo(returned(ScriptValue.Text("here")))
        assertThat(next).isEqualTo(returned(ScriptValue.Undefined))
    }

    /**
     * Each is something a script does to its globals or to what it is given, and then what a later script reads
     * of it, which is the same as on an engine no script has touched.
     */
    @TestFactory
    fun `what a script does to its globals and built-ins does not reach the next evaluation`(): List<DynamicTest> = listOf(
        Left("a global defined as not listed", NOT_LISTED, "typeof sticky", ScriptValue.Text("undefined")),
        Left("a global under a symbol", "globalThis[Symbol.for('key')] = 1", "typeof globalThis[Symbol.for('key')]", ScriptValue.Text("undefined")),
        Left("output, assigned a number,", "output = 5", "typeof output", ScriptValue.Text("object")),
        Left("output, deleted,", "delete globalThis.output", "typeof output", ScriptValue.Text("object")),
        Left("output, assigned a list,", "output = [1, 2]", "Array.isArray(output)", ScriptValue.Bool(false)),
        Left("the platform maestro gives, assigned,", "maestro.platform = 'changed'", "maestro.platform", ScriptValue.Text("unknown")),
        Left("json, replaced,", "json = () => 'replaced'", """json('{"a": 1}').a""", ScriptValue.Number(1.0)),
        Left("a method of a JavaScript built-in, replaced,", "JSON.parse = () => 'replaced'", "JSON.parse('1')", ScriptValue.Number(1.0)),
        Left("the prototype of every object, added to,", "Object.prototype.leak = 'x'", "typeof ({}).leak", ScriptValue.Text("undefined")),
    ).map { left ->
        DynamicTest.dynamicTest("${left.what} is as it was on the next evaluation") {
            inAnEngine { scripts ->
                assertThat(scripts.run(left.script, scope())).isInstanceOf(ScriptOutcome.Returned::class.java)

                assertThat(scripts.evaluate(left.read, scope())).isEqualTo(returned(left.expected))
            }
        }
    }

    /**
     * What a script left behind for the next one to trip over.
     *
     * @property what the words for it in the case's name.
     * @property read what the next script evaluates, which gives [expected] on an engine no script has touched.
     */
    private class Left(val what: String, val script: String, val read: String, val expected: ScriptValue)

    /** A frozen global object takes no new variable. The next evaluation has one of its own, with its env in it. */
    @Test
    fun `a script that freezes the global object leaves the next evaluation working`() = inAnEngine { scripts ->
        val froze = scripts.run("Object.freeze(globalThis)", scope())
        val next = scripts.evaluate("""NAME + (1 + 1)""", scope(env = mapOf("NAME" to "Ann")))

        assertThat(froze).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat(next).isEqualTo(returned(ScriptValue.Text("Ann2")))
    }

    /** A global defined as not configurable cannot be deleted. The next evaluation does not have it. */
    @Test
    fun `a global that cannot be deleted leaves the next evaluation working`() = inAnEngine { scripts ->
        val script = "Object.defineProperty(globalThis, 'stuck', {value: 1, enumerable: true, configurable: false}); stuck"

        val defined = scripts.evaluate(script, scope(env = mapOf("A" to "a", "Z" to "z")))
        val next = scripts.evaluate("[typeof stuck, typeof A, typeof Z, NAME]", scope(env = mapOf("NAME" to "Ann")))

        assertThat(defined).isEqualTo(returned(ScriptValue.Number(1.0)))
        val expected = listOf("undefined", "undefined", "undefined", "Ann").map { ScriptValue.Text(it) }
        assertThat(next).isEqualTo(returned(ScriptValue.ListOf(expected)))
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
    fun `output survives from one evaluation to the next`() = inAnEngine { scripts ->
        val set = scripts.run("""output.name = "Ann"""", scope())
        val read = scripts.evaluate("output.name", scope())

        assertThat(set).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat(read).isEqualTo(returned(ScriptValue.Text("Ann")))
    }

    /**
     * As 2.x: `output` is what the name holds when the script ends, so a script can write it whole. What the
     * object it replaced held is gone with it.
     */
    @Test
    fun `an object a script assigns to output is what the next evaluation reads as output`() = inAnEngine { scripts ->
        scripts.run("""output.before = "replaced"""", scope())

        val assigned = scripts.run("output = {name: 'Ann', tags: ['a', 'b']}", scope())
        val read = scripts.evaluate("[output.name, output.tags[1], typeof output.before]", scope())

        assertThat(assigned).isInstanceOf(ScriptOutcome.Returned::class.java)
        val expected = listOf("Ann", "b", "undefined").map { ScriptValue.Text(it) }
        assertThat(read).isEqualTo(returned(ScriptValue.ListOf(expected)))
    }

    /** The script that put the function there does not fail, as in 2.x. The function is not there for the next. */
    @Test
    fun `output keeps data from one evaluation to the next, and a function in it is dropped`() = inAnEngine { scripts ->
        val set = scripts.run("""output.user = {name: "Ann", tags: ["a", "b"], age: 30, none: null}; output.greet = () => "hi"""", scope())
        val read = scripts.evaluate(
            "[output.user.name, output.user.tags[1], output.user.age, output.user.none, typeof output.greet]",
            scope(),
        )

        assertThat(set).isInstanceOf(ScriptOutcome.Returned::class.java)
        val expected = listOf(
            ScriptValue.Text("Ann"),
            ScriptValue.Text("b"),
            ScriptValue.Number(THIRTY),
            ScriptValue.Null,
            ScriptValue.Text("undefined"),
        )
        assertThat(read).isEqualTo(returned(ScriptValue.ListOf(expected)))
    }

    /**
     * `output` is carried as JSON text, so the next evaluation reads what JSON makes of it. Each row is what one
     * script leaves and what the next reads. The rows marked 2.x are where 2.x, which keeps the object itself,
     * gives something else.
     */
    @Test
    fun `what output keeps and what it loses from one evaluation to the next`() {
        val nulls = ScriptValue.ListOf(listOf(ScriptValue.Null, ScriptValue.Null))
        val rows = listOf(
            // 2.x: the key is there, with the value undefined.
            Carried("output.gone = undefined", "'gone' in output", ScriptValue.Bool(false)),
            Carried("output.list = [undefined, undefined]", "output.list", nulls),
            // 2.x: a Date, with its methods.
            Carried("output.at = new Date(Date.UTC(2020, 0, 2, 3, 4, 5))", "output.at", ScriptValue.Text("2020-01-02T03:04:05.000Z")),
            // 2.x: NaN and Infinity.
            Carried("output.n = [NaN, Infinity]", "output.n", nulls),
            Carried("output.zero = -0", "Object.is(output.zero, 0)", ScriptValue.Bool(true)),
            Carried("output.n = [0.1 + 0.2, 2 ** 53 + 2]", "output.n[0] === 0.1 + 0.2 && output.n[1] === 2 ** 53 + 2", ScriptValue.Bool(true)),
            // 2.x: the order of a hash map, which is not the order written.
            Carried("output.z = 0; output.a = 0; output.m = 0; output[2] = 0; output[1] = 0", "Object.keys(output).join()", ORDER_WRITTEN),
            Carried("output.a = {b: {c: {d: [0, {e: 'deep'}]}}}", "output.a.b.c.d[1].e", ScriptValue.Text("deep")),
            // 2.x: the function, which a later script can call.
            Carried("output.greet = () => 'hi'", "'greet' in output", ScriptValue.Bool(false)),
        )

        rows.forEach { row ->
            inAnEngine { scripts ->
                val left = scripts.run(row.leaves, scope())
                val read = scripts.evaluate(row.reads, scope())

                assertWithMessage(row.leaves).that(left).isInstanceOf(ScriptOutcome.Returned::class.java)
                assertWithMessage(row.leaves).that(read).isEqualTo(returned(row.expected))
            }
        }
    }

    /** What one script [leaves] in `output`, and what the next one [reads] of it. */
    private class Carried(val leaves: String, val reads: String, val expected: ScriptValue)

    /**
     * In turn: `output` that contains itself, a BigInt in it, and an `output` that says it is to be written as
     * a number, or as nothing. None can be written as the data of an object, so the script that left it fails,
     * and `output` is what it was before that script.
     */
    @Test
    fun `a script that leaves in output what cannot be kept as data fails, and output is as it was before`() {
        val cannotBeKept =
            listOf("output.self = output", "output.big = 1n", "output.toJSON = () => 5", "output.toJSON = () => undefined")
        cannotBeKept.forEach { leaves ->
            inAnEngine { scripts ->
                scripts.run("""output.before = "kept"""", scope())

                val left = scripts.run("output.during = 1; $leaves", scope())
                val read = scripts.evaluate("[output.before, typeof output.during]", scope())

                assertWithMessage(leaves).that(left).isInstanceOf(ScriptOutcome.Threw::class.java)
                assertWithMessage(leaves).that((left as ScriptOutcome.Threw).failure.code).isEqualTo(SCRIPT_THREW)
                assertWithMessage(leaves).that(left.failure.message).contains("output")
                val expected = listOf(ScriptValue.Text("kept"), ScriptValue.Text("undefined"))
                assertWithMessage(leaves).that(read).isEqualTo(returned(ScriptValue.ListOf(expected)))
            }
        }
    }

    /**
     * An `output` written as a number has a first character that is not an object's, and one written as nothing
     * has no text at all. The script's author did the same thing in both and reads the same message, which is
     * not JavaScript's error for the engine's own look at a text that is not there.
     */
    @Test
    fun `an output written as nothing fails with the message of one written as something else`() = inAnEngine { scripts ->
        val messages = listOf("output.toJSON = () => 5", "output.toJSON = () => undefined")
            .map { leaves -> (scripts.run(leaves, scope()) as? ScriptOutcome.Threw)?.failure?.message }

        assertThat(messages[0]).contains("output")
        assertThat(messages[1]).isEqualTo(messages[0])
    }

    @Test
    fun `what a script put in output before it threw is kept`() = inAnEngine { scripts ->
        val threw = scripts.run("""output.before = "kept"; throw new Error("after")""", scope())
        val read = scripts.evaluate("output.before", scope())

        assertThat(threw).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat(read).isEqualTo(returned(ScriptValue.Text("kept")))
    }

    /** Nothing but a script sets it in the spike: `copyTextFrom` is not built. Text is kept, and nothing else is. */
    @Test
    fun `maestro copiedText keeps text from one evaluation to the next`() = inAnEngine { scripts ->
        val before = scripts.evaluate("maestro.copiedText", scope())
        scripts.run("""maestro.copiedText = "copied"""", scope())
        val text = scripts.evaluate("maestro.copiedText", scope())
        scripts.run("maestro.copiedText = {not: 'text'}", scope())
        val notText = scripts.evaluate("maestro.copiedText", scope())

        assertThat(before).isEqualTo(returned(ScriptValue.Null))
        assertThat(text).isEqualTo(returned(ScriptValue.Text("copied")))
        assertThat(notText).isEqualTo(returned(ScriptValue.Null))
    }

    @Test
    fun `console log is returned with the evaluation`() = inAnEngine { scripts ->
        val printed = scripts.run("""console.log("one"); console.log("two")""", scope())
        val next = scripts.evaluate("1 + 1", scope())

        assertThat(printed).isInstanceOf(ScriptOutcome.Returned::class.java)
        assertThat(printed.console).containsExactly("one", "two").inOrder()
        assertThat(next).isEqualTo(returned(ScriptValue.Number(2.0)))
    }

    @Test
    fun `an empty line a script prints is a line`() = inAnEngine { scripts ->
        val alone = scripts.run("""console.log("")""", scope())
        val among = scripts.run("""console.log("one"); console.log(""); console.log("")""", scope())
        val nothing = scripts.run("1 + 1", scope())

        assertThat(alone.console).containsExactly("")
        assertThat(among.console).containsExactly("one", "", "").inOrder()
        assertThat(nothing.console).isEmpty()
    }

    /**
     * The process's stderr is swapped for the length of the case, from before the engine starts, so anything the
     * engine writes to it is seen here whenever the engine takes the stream.
     */
    @Test
    fun `console error and console warn are returned with the evaluation, not written to stderr`() {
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

    /**
     * A list of any length costs a script nothing to make, and reading one item by item costs the engine its
     * memory. In turn: the longest list JavaScript has, one item past the limit, and two lists that pass it
     * together. A list of exactly the limit is read.
     */
    @Test
    fun `a list of more items than the engine reads fails the script`() = inAnEngine { scripts ->
        val tooLong = listOf(
            "new Array(2 ** 32 - 1)",
            "new Array($MOST_ITEMS + 1)",
            "[new Array($MOST_ITEMS / 2), new Array($MOST_ITEMS / 2)]",
        )

        val atTheLimit = scripts.evaluate("new Array($MOST_ITEMS)", scope())
        val outcomes = tooLong.associateWith { runCatching { scripts.evaluate(it, scope()) } }

        assertThat(atTheLimit).isEqualTo(returned(ScriptValue.ListOf(List(MOST_ITEMS) { ScriptValue.Undefined })))
        outcomes.forEach { (script, outcome) ->
            assertWithMessage(script).that(outcome.exceptionOrNull()).isNull()
            assertWithMessage(script).that(outcome.getOrNull()).isInstanceOf(ScriptOutcome.Threw::class.java)
            val failure = (outcome.getOrNull() as ScriptOutcome.Threw).failure
            assertWithMessage(script).that(failure.code).isEqualTo(SCRIPT_THREW)
            assertWithMessage(script).that(failure.message).contains("list")
        }
    }

    /** Reading a list inside a list goes one level down for each. A list nested exactly to the limit is read. */
    @Test
    fun `lists nested deeper than the engine reads fail the script`() = inAnEngine { scripts ->
        val nested = "(() => { let list = []; for (let level = 1; level < %d; level++) list = [list]; return list })()"

        val atTheLimit = scripts.evaluate(nested.format(DEEPEST_LIST), scope())
        val tooDeep = runCatching { scripts.evaluate(nested.format(DEEPEST_LIST + 1), scope()) }
        val farTooDeep = runCatching { scripts.evaluate(nested.format(FAR_TOO_DEEP), scope()) }

        assertThat(atTheLimit).isInstanceOf(ScriptOutcome.Returned::class.java)
        listOf(tooDeep, farTooDeep).forEach { outcome ->
            assertThat(outcome.exceptionOrNull()).isNull()
            assertThat(outcome.getOrNull()).isInstanceOf(ScriptOutcome.Threw::class.java)
            val failure = (outcome.getOrNull() as ScriptOutcome.Threw).failure
            assertThat(failure.code).isEqualTo(SCRIPT_THREW)
            assertThat(failure.message).contains("list")
        }
    }

    /** `null` and `undefined` are two values, a whole BigInt is a number, and a list is read item by item. */
    @Test
    fun `a script's value is read by its own kind`() = inAnEngine { scripts ->
        val kinds = mapOf(
            "null" to ScriptValue.Null,
            "undefined" to ScriptValue.Undefined,
            "'text'" to ScriptValue.Text("text"),
            "1.5" to ScriptValue.Number(ONE_AND_A_HALF),
            "2n" to ScriptValue.Number(2.0),
            "false" to ScriptValue.Bool(false),
            "(() => 1)" to ScriptValue.Other("a function"),
            "({a: 1})" to ScriptValue.Other("an object"),
            "[1, [null, undefined]]" to ScriptValue.ListOf(
                listOf(ScriptValue.Number(1.0), ScriptValue.ListOf(listOf(ScriptValue.Null, ScriptValue.Undefined))),
            ),
        )

        kinds.forEach { (script, kind) ->
            assertWithMessage(script).that(scripts.evaluate(script, scope())).isEqualTo(returned(kind))
        }
    }

    /** A number in a field is a double. A BigInt that no double holds exactly is not rounded into one. */
    @Test
    fun `a whole number too large for a number is not read as one`() = inAnEngine { scripts ->
        val outcome = scripts.evaluate("2n ** 80n + 1n", scope())

        assertThat(outcome).isEqualTo(returned(ScriptValue.Other("a whole number too large to be read exactly")))
    }

    @Test
    fun `what a script printed before it threw comes back with the failure`() = inAnEngine { scripts ->
        val outcome = scripts.run("""console.log("before"); throw new Error("after")""", scope())

        assertThat(outcome).isInstanceOf(ScriptOutcome.Threw::class.java)
        assertThat(outcome.console).containsExactly("before")
    }

    @Test
    fun `maestro platform is the device's platform, or unknown when there is none`() {
        val platforms = listOf(DevicePlatform.Android, DevicePlatform.Ios, null).map { platform ->
            GraalScripts(proxy = null, platform) { _, _ -> null }.use { it.evaluate("maestro.platform", scope()) }
        }

        assertThat(platforms).containsExactly(
            returned(ScriptValue.Text("android")),
            returned(ScriptValue.Text("ios")),
            returned(ScriptValue.Text("unknown")),
        ).inOrder()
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

    private companion object {
        const val THIRTY = 30.0
        const val ONE_AND_A_HALF = 1.5

        /** The keys `z`, `a`, `m`, `2` and `1` in the order JavaScript lists them: whole numbers first, then as written. */
        val ORDER_WRITTEN = ScriptValue.Text("1,2,z,a,m")

        /** The most items the engine reads of a script's value, in all its lists together. */
        const val MOST_ITEMS = 100_000

        /** How many lists deep the engine reads: a list in a list is two. */
        const val DEEPEST_LIST = 100

        /** A depth that overflows the stack of an engine that reads a level with a call and has no limit. */
        const val FAR_TOO_DEEP = 50_000

        /** A global the global object does not list among its members. */
        const val NOT_LISTED = "Object.defineProperty(globalThis, 'sticky', {value: 'x', enumerable: false, configurable: true})"
    }
}
