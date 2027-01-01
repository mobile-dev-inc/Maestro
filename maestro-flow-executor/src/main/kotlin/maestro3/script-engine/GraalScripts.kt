package maestro.flowexecutor.maestro3.scriptengine

import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.Scripts
import org.graalvm.polyglot.Context
import org.graalvm.polyglot.EnvironmentAccess
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.PolyglotAccess
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.io.IOAccess
import org.graalvm.polyglot.proxy.ProxyExecutable
import java.io.ByteArrayOutputStream
import java.net.URI

/**
 * The script port over GraalJS, sandboxed: a script reaches nothing of the host but the API it is given.
 *
 * Constructing one starts nothing and cannot throw: no JavaScript engine exists and no proxy is checked until
 * the first call, so the execution builds it before it is ready to catch anything.
 *
 * It keeps no variable from one call to the next. What lasts as long as the engine is `output`, and nothing
 * else a script can write to.
 *
 * @param proxy the proxy a script's HTTP requests go through, or null for none.
 * @param platform what a script reads as `maestro.platform`.
 * @param readFile the bytes of a file a script uploads, by what the script was given and the path as the
 * script writes it, or null when the script may not have it. The engine opens no file and resolves no path.
 */
internal class GraalScripts(
    proxy: URI?,
    private val platform: DevicePlatform?,
    private val readFile: (scope: ScriptScope, reference: String) -> ByteArray?,
) : Scripts {

    /** What `console.log` printed during the call that is executing. */
    private val printed = ByteArrayOutputStream()
    private val http = lazy { ScriptHttp(proxy) }
    private val started = lazy { start() }

    override fun syntaxError(source: String): String? = try {
        started.value.context.parse(JS, source)
        null
    } catch (thrown: PolyglotException) {
        thrown.message ?: "the script does not parse"
    }

    override fun evaluate(source: String, scope: ScriptScope): ScriptOutcome = call(source, scope)

    override fun run(script: String, scope: ScriptScope): ScriptOutcome = call(script, scope)

    override fun stop() = Unit

    override fun close() {
        if (started.isInitialized()) started.value.context.close(true)
    }

    private fun call(source: String, scope: ScriptScope): ScriptOutcome {
        val js = started.value
        val globals = js.context.getBindings(JS)
        printed.reset()
        return try {
            // A variable with the name of something the engine gives would take that thing away, so it is left out.
            scope.env.filterKeys { it !in js.given }.forEach { (name, value) -> globals.putMember(name, value) }
            globals.putMember("http", JsApi(http.value) { reference -> readFile(scope, reference) })
            ScriptOutcome.Returned(js.scriptValue(js.evaluate.execute(source)), console())
        } catch (thrown: PolyglotException) {
            ScriptOutcome.Threw(failureOf(thrown), console())
        } finally {
            // The call's variables and any global the script made: no variable is there for the next call.
            globals.memberKeys.filter { it !in js.given }.forEach { globals.removeMember(it) }
        }
    }

    /** The failure a part of the API threw, or the one any thrown script gets. */
    private fun failureOf(thrown: PolyglotException): ScriptFailed {
        val fromApi = if (thrown.isHostException) thrown.asHostException() as? ScriptApiFailure else null
        return fromApi?.failure ?: ScriptFailed(FailureCodes.SCRIPT_THREW, thrown.message ?: "the script threw")
    }

    private fun console(): List<String> = printed.toString(Charsets.UTF_8).removeSuffix("\n").lines().filter { it.isNotEmpty() }

    /**
     * Starts GraalJS with nothing of the host allowed: no file or socket, no Java class, no thread, process or
     * native code, no process env, and of a host object only the methods marked [HostAccess.Export].
     */
    private fun start(): Started {
        val context = Context.newBuilder(JS)
            .allowHostAccess(HostAccess.newBuilder().allowAccessAnnotatedBy(HostAccess.Export::class.java).build())
            .allowHostClassLookup { false }
            .allowHostClassLoading(false)
            .allowIO(IOAccess.NONE)
            .allowCreateThread(false)
            .allowCreateProcess(false)
            .allowNativeAccess(false)
            .allowEnvironmentAccess(EnvironmentAccess.NONE)
            .allowPolyglotAccess(PolyglotAccess.NONE)
            .allowExperimentalOptions(false)
            .option("engine.WarnInterpreterOnly", "false")
            .option("js.strict", "true")
            .out(printed)
            .build()
        val notBuilt = ProxyExecutable { (name) ->
            val message = "`${name.asString()}` is not built yet in Maestro 3"
            throw ScriptApiFailure(ScriptFailed(Maestro3FailureCodes.SCRIPT_API_NOT_BUILT, message))
        }
        context.eval(JS, SET_UP).execute(notBuilt, platformName())
        return Started(
            context = context,
            evaluate = context.eval(JS, EVALUATE),
            isUndefined = context.eval(JS, "(value) => value === undefined"),
            given = context.getBindings(JS).memberKeys.toSet(),
        )
    }

    private fun platformName(): String = when (platform) {
        DevicePlatform.Android -> "android"
        DevicePlatform.Ios -> "ios"
        null -> "unknown"
    }

    /**
     * A JavaScript engine that has started.
     *
     * @property evaluate the function that evaluates a script's text.
     * @property given the names of the globals a script is given, which last as long as the engine.
     */
    private class Started(val context: Context, val evaluate: Value, private val isUndefined: Value, val given: Set<String>) {

        /** What [value] is, by its own kind. Nothing is coerced. */
        fun scriptValue(value: Value): ScriptValue = when {
            value.isString -> ScriptValue.Text(value.asString())
            value.isBoolean -> ScriptValue.Bool(value.asBoolean())
            value.isNumber && value.fitsInDouble() -> ScriptValue.Number(value.asDouble())
            value.isNull -> if (isUndefined.execute(value).asBoolean()) ScriptValue.Undefined else ScriptValue.Null
            value.hasArrayElements() -> ScriptValue.ListOf(List(value.arraySize.toInt()) { scriptValue(value.getArrayElement(it.toLong())) })
            value.canExecute() -> ScriptValue.Other("a function")
            else -> ScriptValue.Other("an object")
        }
    }

    private companion object {
        const val JS = "js"

        /**
         * Takes away the globals GraalJS gives that reach outside the script: the ones that load and evaluate
         * other code, the ones that print, and the ones that name Java. Then it adds what a script is given
         * that is not a host object. `faker` and `relativePoint` are there to say they are not built.
         *
         * A variable nobody declared reads as `undefined` and is not an error, so `NAME || "default"` works: the
         * global object's prototype says it has every name.
         */
        val SET_UP = """
            (function (notBuilt, platform) {
            for (const name of ["load", "loadWithNewGlobal", "require", "print", "printErr", "Graal",
                                "Java", "Packages", "java", "javafx", "javax", "com", "org", "edu"]) {
                delete globalThis[name]
            }
            Object.setPrototypeOf(globalThis, new Proxy(Object.prototype, { has() { return true } }))
            globalThis.output = {}
            globalThis.json = (text) => JSON.parse(text)
            globalThis.maestro = { platform: platform, copiedText: null }
            globalThis.faker = new Proxy({}, { get() { notBuilt("faker") } })
            globalThis.relativePoint = () => notBuilt("relativePoint")
            })
        """.trimIndent()

        /**
         * Evaluates the text it is given and gives what its last statement gave. What the text declares is
         * gone when the function returns.
         */
        const val EVALUATE = "(function () { return eval(arguments[0]) })"
    }
}
