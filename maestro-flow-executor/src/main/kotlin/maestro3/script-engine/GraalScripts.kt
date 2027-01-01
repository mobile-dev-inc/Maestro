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
import org.graalvm.polyglot.Engine
import org.graalvm.polyglot.EnvironmentAccess
import org.graalvm.polyglot.HostAccess
import org.graalvm.polyglot.PolyglotAccess
import org.graalvm.polyglot.PolyglotException
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.io.IOAccess
import org.graalvm.polyglot.proxy.ProxyExecutable
import java.io.ByteArrayOutputStream
import java.net.URI
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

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

    /**
     * What the script's `console` printed during the call that is executing: `console.error` and `console.warn`
     * are written to the same place as `console.log`, in the order printed, and never to the process's stderr.
     */
    private val printed = ByteArrayOutputStream()
    private val http = ScriptHttp(proxy)
    private val started = lazy { start() }
    private val calls = Calls()

    override fun syntaxError(source: String): String? = try {
        started.value.context.parse(JS, source)
        null
    } catch (thrown: PolyglotException) {
        thrown.message ?: "the script does not parse"
    }

    override fun evaluate(source: String, scope: ScriptScope): ScriptOutcome = call(source, scope)

    override fun run(script: String, scope: ScriptScope): ScriptOutcome = call(script, scope)

    /**
     * It returns when the script has ended, or after [STOP_LIMIT] when the script is somewhere a stop cannot reach,
     * such as a read function that does not return. That script is still told to stop: its evaluation ends as
     * stopped whenever it comes back.
     *
     * A stop that comes after a call has begun and before the engine is executing its script is kept for that
     * call, which ends as soon as it gets there. A stop when no call has begun does nothing.
     */
    override fun stop() = synchronized(calls) {
        if (!calls.executing) return
        calls.stopAsked = true
        calls.requests?.cancel()
        // A script the engine has not entered yet is not waited for: the call sees that a stop was asked for.
        if (started.isInitialized()) interrupt(started.value.context)
    }

    private fun interrupt(context: Context) {
        try {
            context.interrupt(STOP_LIMIT)
        } catch (ignored: TimeoutException) {
            // The script did not end within the limit. Nothing more can be done to it from here.
        }
    }

    /** A script that is still executing is ended. */
    override fun close() {
        calls.requests?.cancel()
        http.close()
        synchronized(calls) {
            if (started.isInitialized()) started.value.engine.close(true)
        }
    }

    /**
     * A stop holds the lock of [calls] until the script has ended. So what is done holding it, before the script
     * and after, is never what a stop interrupts, and the only thing a stop can reach is the script. Nothing done
     * holding it executes the script's code.
     */
    private fun call(source: String, scope: ScriptScope): ScriptOutcome {
        val requests = http.requests()
        synchronized(calls) {
            calls.executing = true
            calls.stopAsked = false
            calls.requests = requests
        }
        val js = started.value
        // A script can catch what the read function throws. A cancellation is kept here, to be thrown on whatever
        // the script did with it.
        var cancelled: CancellationException? = null
        val readForScope = { reference: String ->
            try {
                readFile(scope, reference)
            } catch (thrown: CancellationException) {
                cancelled = thrown
                throw thrown
            }
        }
        synchronized(calls) {
            printed.reset()
            js.give(scope, JsApi(requests, readForScope))
        }
        var read: ScriptValue? = null
        var itself = false
        var threw: PolyglotException? = null
        // Entered before the look at whether a stop was asked for: from here on a stop reaches the script.
        js.context.enter()
        try {
            // The value is read here, entered and holding no lock, because reading an item of a list can execute
            // the script's own code: a stop reaches that too, and what it throws is the script's.
            if (!calls.stopAsked) {
                read = js.scriptValue(js.evaluate.execute(source))
                itself = read == null
            }
        } catch (thrown: PolyglotException) {
            threw = thrown
        } finally {
            js.context.leave()
        }
        return synchronized(calls) {
            calls.executing = false
            // Nothing is left to take back from an engine that was closed under the script.
            if (threw?.isCancelled == true) return failed(FailureCodes.SCRIPT_THREW, "the script engine was closed")
            try {
                cancelled?.let { throw it }
                when {
                    calls.stopAsked || threw?.isInterrupted == true -> failed(FailureCodes.SCRIPT_THREW, "the script was stopped")
                    threw != null -> ScriptOutcome.Threw(failureOf(threw), console())
                    itself -> failed(FailureCodes.SCRIPT_THREW, "the script gave a list that contains itself")
                    else -> ScriptOutcome.Returned(checkNotNull(read), console())
                }
            } finally {
                js.takeBack()
            }
        }
    }

    /** Puts in what a script has for one call: the scope's variables, and [http], which reads files for that scope. */
    private fun Started.give(scope: ScriptScope, http: JsApi) {
        val globals = context.getBindings(JS)
        // A variable with the name of a global that lasts would take that global away, so it is left out. `http`
        // is put in after the variables, so it wins over one with its name.
        scope.env.filterKeys { it !in given }.forEach { (name, value) -> globals.putMember(name, value) }
        globals.putMember("http", http)
    }

    /** Takes out the call's variables and any global the script made: no variable is there for the next call. */
    private fun Started.takeBack() {
        val globals = context.getBindings(JS)
        globals.memberKeys.filter { it !in given }.forEach { globals.removeMember(it) }
    }

    private fun failed(code: String, message: String) = ScriptOutcome.Threw(ScriptFailed(code, message), console())

    /**
     * The failure of a script that threw: the one a part of the API threw, or the one any thrown script gets.
     *
     * Only what the script did is its failure. An exception from the executor's side of the engine, which is the
     * read function and the engine's own code, and an error inside GraalJS, are thrown on as they are.
     */
    private fun failureOf(thrown: PolyglotException): ScriptFailed = when {
        thrown.isHostException -> (thrown.asHostException() as? ScriptApiFailure)?.failure ?: throw thrown.asHostException()
        thrown.isInternalError -> throw thrown
        else -> ScriptFailed(FailureCodes.SCRIPT_THREW, "${thrown.message}")
    }

    private fun console(): List<String> {
        val text = printed.toString(Charsets.UTF_8).removeSuffix("\n")
        return if (text.isEmpty()) emptyList() else text.lines()
    }

    /**
     * Starts GraalJS with nothing of the host allowed: no file or socket, no Java class, no thread, process or
     * native code, no process env, and of a host object only the methods marked [HostAccess.Export].
     *
     * Looking up a Java class is refused by not being allowed: the builder is not told a rule for it. Telling it
     * one, even a rule that refuses every class, makes GraalJS give a script `Java`, `Packages` and the names of
     * Java's top packages.
     */
    private fun start(): Started {
        // The engine is built here and not left to the context, which would build one that reads the JVM's
        // `polyglot.*` system properties as options.
        val engine = Engine.newBuilder(JS).useSystemProperties(false).option("engine.WarnInterpreterOnly", "false").build()
        val context = Context.newBuilder(JS)
            .engine(engine)
            .allowHostAccess(HostAccess.newBuilder().allowAccessAnnotatedBy(HostAccess.Export::class.java).build())
            .allowHostClassLoading(false)
            .allowIO(IOAccess.NONE)
            .allowCreateThread(false)
            .allowCreateProcess(false)
            .allowNativeAccess(false)
            .allowEnvironmentAccess(EnvironmentAccess.NONE)
            .allowPolyglotAccess(PolyglotAccess.NONE)
            .allowExperimentalOptions(false)
            .option("js.strict", "true")
            .out(printed)
            .err(printed)
            .build()
        val notBuilt = ProxyExecutable { (name) ->
            val message = "`${name.asString()}` is not built yet in Maestro 3"
            throw ScriptApiFailure(ScriptFailed(Maestro3FailureCodes.SCRIPT_API_NOT_BUILT, message))
        }
        context.eval(JS, SET_UP).execute(notBuilt, platformName())
        return Started(
            engine = engine,
            context = context,
            evaluate = context.eval(JS, EVALUATE),
            isUndefined = context.eval(JS, "(value) => value === undefined"),
            given = context.eval(JS, "Object.getOwnPropertyNames(globalThis)").let { names ->
                List(names.arraySize.toInt()) { names.getArrayElement(it.toLong()).asString() }.toSet()
            },
        )
    }

    private fun platformName(): String = when (platform) {
        DevicePlatform.Android -> "android"
        DevicePlatform.Ios -> "ios"
        null -> "unknown"
    }

    /**
     * Whether a call is executing and whether it was asked to stop. A stop comes from another thread: both are
     * written holding this object's lock, and [stopAsked] is also read without it, by the call that is executing.
     *
     * @property requests the HTTP requests of the call that is executing, or of the last one.
     */
    private class Calls(
        var executing: Boolean = false,
        @Volatile var stopAsked: Boolean = false,
        @Volatile var requests: ScriptRequests? = null,
    )

    /**
     * A JavaScript engine that has started.
     *
     * @property evaluate the function that evaluates a script's text.
     * @property given the names of the globals that last as long as the engine: what a script is given, and
     * every global JavaScript itself has, whether or not it is listed among the global object's members.
     */
    private class Started(
        val engine: Engine,
        val context: Context,
        val evaluate: Value,
        private val isUndefined: Value,
        val given: Set<String>,
    ) {

        /**
         * What [value] is, by its own kind. Nothing is coerced. Null when it is a list that contains itself,
         * which has no end to read to.
         *
         * @param inside the lists [value] is an item of, from the outermost in.
         */
        fun scriptValue(value: Value, inside: List<Value> = emptyList()): ScriptValue? = when {
            value.isString -> ScriptValue.Text(value.asString())
            value.isBoolean -> ScriptValue.Bool(value.asBoolean())
            value.isNumber && value.fitsInDouble() -> ScriptValue.Number(value.asDouble())
            value.isNull -> if (isUndefined.execute(value).asBoolean()) ScriptValue.Undefined else ScriptValue.Null
            value.hasArrayElements() -> items(value, inside)?.let { ScriptValue.ListOf(it) }
            value.canExecute() -> ScriptValue.Other("a function")
            else -> ScriptValue.Other("an object")
        }

        /** The items of [list], or null when it is one of the lists it is [inside] or an item of it contains itself. */
        private fun items(list: Value, inside: List<Value>): List<ScriptValue>? {
            if (inside.any { it == list }) return null
            val items =
                List(list.arraySize.toInt()) { index -> scriptValue(list.getArrayElement(index.toLong()), inside + list) }
            return items.filterNotNull().takeIf { it.size == items.size }
        }
    }

    private companion object {
        const val JS = "js"

        /** How long a stop waits for the script to end. */
        val STOP_LIMIT: Duration = Duration.ofSeconds(2)

        /**
         * Takes away the globals GraalJS gives that reach outside the script: the ones that load and evaluate
         * other code, the ones that print, and the one that tells about the engine. Then it adds what a script is
         * given that is not a host object. `faker` and `relativePoint` are there to say they are not built.
         *
         * A variable nobody declared reads as `undefined` and is not an error, so `NAME || "default"` works: the
         * global object's prototype says it has every name.
         */
        val SET_UP = """
            (function (notBuilt, platform) {
                for (const name of ["load", "loadWithNewGlobal", "print", "printErr", "Graal"]) {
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
