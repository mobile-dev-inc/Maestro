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
import org.graalvm.polyglot.Source
import org.graalvm.polyglot.Value
import org.graalvm.polyglot.io.IOAccess
import org.graalvm.polyglot.proxy.ProxyArray
import org.graalvm.polyglot.proxy.ProxyExecutable
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URI
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeoutException

/**
 * The script port over GraalJS, sandboxed: a script reaches nothing of the host but the API it is given.
 *
 * Constructing one starts nothing and cannot throw: no JavaScript engine exists and no proxy is checked until
 * the first evaluation, so the execution builds it before it is ready to catch anything.
 *
 * Every evaluation has a JavaScript world of its own, made for it and thrown away after it. So nothing a script
 * does to its globals, to what it is given or to JavaScript's own objects, and no job it left queued, is there
 * for the next one. Two things are carried from one evaluation to the next, as data the engine reads out at the
 * end of one and puts back at the start of the next: what `output` holds, and the text in `maestro.copiedText`.
 *
 * One evaluation executes at a time.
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

    private val http = ScriptHttp(proxy)

    /**
     * What the evaluations share, which is code and no state. It is built here and not left to a context, which
     * would build one that reads the JVM's `polyglot.*` system properties as options.
     */
    private val engine = lazy {
        Engine.newBuilder(JS).useSystemProperties(false).option("engine.WarnInterpreterOnly", "false").build()
    }

    /** Held to read and write [executing], [inUse] and [closed] together, and to close [engine]. Never while a script executes. */
    private val lock = Any()

    /** The evaluation that is executing. A stop reads it from another thread. */
    @Volatile
    private var executing: Evaluation? = null
    private var closed = false

    /** How many evaluations and syntax checks have a world on [engine] now. GraalJS refuses to close an engine that has one in use. */
    private var inUse = 0

    /** What the last evaluation left for the next. Only the thread that evaluates reads and writes it. */
    private var kept = Kept(output = "{}", copiedText = null)

    /** A close does not end a check that is parsing, which would come back as a syntax error. See [close]. */
    override fun syntaxError(source: String): String? = onTheEngine { startedEngine ->
        sandboxed(startedEngine, OutputStream.nullOutputStream()).use { context ->
            try {
                context.parse(JS, source)
                null
            } catch (thrown: PolyglotException) {
                "${thrown.message}"
            }
        }
    }

    override fun evaluate(source: String, scope: ScriptScope): ScriptOutcome = evaluation(source, scope)

    override fun run(script: String, scope: ScriptScope): ScriptOutcome = evaluation(script, scope)

    /**
     * It returns when the script has ended, or after [STOP_LIMIT] when the script is somewhere a stop cannot reach,
     * such as a read function that does not return. That script is still told to stop: its evaluation ends as
     * stopped whenever it comes back, unless the script itself goes on from there, and then a close asks again.
     * Either way the thread that evaluated is not left interrupted by the stop.
     *
     * A stop that comes after an evaluation has begun and before its script can be reached interrupts nothing:
     * it is kept for that evaluation, which executes no script and ends as stopped. A stop when no evaluation has
     * begun does nothing.
     */
    override fun stop() {
        executing?.stop()
    }

    /**
     * A script that is still executing is stopped, as by [stop] and with its limit. The engine is closed when
     * nothing is using it: here, or when the script that did not stop in time comes back, or when a syntax check
     * that was parsing has ended. It never throws for what is still using the engine.
     */
    override fun close() {
        val stillExecuting = synchronized(lock) {
            closed = true
            executing
        }
        stillExecuting?.stop()
        http.close()
        synchronized(lock) { if (inUse == 0) closeEngine() }
    }

    private fun evaluation(source: String, scope: ScriptScope): ScriptOutcome {
        val evaluation = Evaluation(scope)
        return onTheEngine(evaluation) { startedEngine ->
            try {
                evaluation.outcome(startedEngine, source)
            } finally {
                evaluation.close()
            }
        }
    }

    /**
     * Does [work] with the engine, started if it was not, and counts it as using the engine until it ends. A
     * close that came meanwhile left the engine open, and whoever is the last to end closes it.
     *
     * @param evaluation the evaluation [work] is, which is the one a stop or a close ends until it has ended, or
     * null when [work] is not one.
     */
    private inline fun <T> onTheEngine(evaluation: Evaluation? = null, work: (Engine) -> T): T {
        val startedEngine = synchronized(lock) {
            check(!closed) { "the script engine is closed" }
            engine.value.also {
                inUse++
                if (evaluation != null) executing = evaluation
            }
        }
        try {
            return work(startedEngine)
        } finally {
            synchronized(lock) {
                if (evaluation != null) executing = null
                inUse--
                if (closed && inUse == 0) closeEngine()
            }
        }
    }

    /** Called holding [lock]. Closing an engine that is closed does nothing. */
    private fun closeEngine() {
        if (engine.isInitialized()) engine.value.close()
    }

    private fun platformName(): String = when (platform) {
        DevicePlatform.Android -> "android"
        DevicePlatform.Ios -> "ios"
        null -> "unknown"
    }

    /**
     * What is carried from one evaluation to the next.
     *
     * @property output what `output` holds, as the JSON text of an object.
     * @property copiedText what `maestro.copiedText` is when it is text, or null.
     */
    private class Kept(val output: String, val copiedText: String?)

    /**
     * One evaluation of a script, in a JavaScript world made for it.
     *
     * A stop comes from another thread. It reaches the script through [context], [stopAsked] and [requests], and
     * everything else here belongs to the thread that evaluates.
     */
    private inner class Evaluation(private val scope: ScriptScope) {

        /**
         * What the script's `console` printed: `console.error` and `console.warn` are written to the same place
         * as `console.log`, in the order printed, and never to the process's stderr.
         */
        private val printed = ByteArrayOutputStream()
        private val requests = http.requests()

        /** The world this evaluation made, for [close]. */
        private var world: Context? = null

        /**
         * The world once the evaluating thread has entered it, which is when a stop can interrupt it. Interrupting
         * a world its thread has not entered yet makes entering it throw.
         *
         * A stop writes [stopAsked] and then reads this. The evaluation writes this and then reads [stopAsked].
         * So one of the two always sees the other: the stop interrupts, or the evaluation sees it was asked for.
         */
        @Volatile
        private var context: Context? = null

        @Volatile
        private var stopAsked = false

        /** A script can catch what the read function throws. A cancellation is kept here, to be thrown on whatever the script did with it. */
        private var cancelled: CancellationException? = null

        /**
         * Evaluates [source] and gives how it ended. The script is [guarded] from when its world is set up until
         * its value and what it left in `output` have been read, since reading either can execute the script's
         * own code: a getter, or a `toJSON`.
         */
        fun outcome(engine: Engine, source: String): ScriptOutcome {
            val world = sandboxed(engine, printed).also { world = it }
            world.enter()
            try {
                // Entered, then given to a stop, then the first look at whether one was asked for.
                context = world
                var made: Value? = null
                var value: ScriptValue? = null
                var unreadable: String? = null
                var left: Kept? = null
                val threw = guarded {
                    val setUp = setUp(world).also { made = it }
                    val reading = ValueReading(setUp.getMember("isUndefined"))
                    value = reading.read(world.eval(EVALUATE).execute(source))
                    unreadable = reading.unreadable
                }
                val notKept = guarded {
                    left = made?.invokeMember("keep")?.let { Kept(it.getArrayElement(0).asString(), it.getArrayElement(1).asString()) }
                }
                cancelled?.let { throw it }
                if (stopAsked) return failed("the script was stopped")
                left?.let { kept = it }
                return when {
                    threw != null -> ScriptOutcome.Threw(threw, console())
                    notKept != null -> failed("`output` cannot be kept for the next evaluation: ${notKept.message}")
                    else -> value?.let { ScriptOutcome.Returned(it, console()) } ?: failed("the script gave $unreadable")
                }
            } finally {
                world.leave()
                // A stop reaches a script that is in host code by interrupting its thread, and a stop that gave up
                // does not take that back. The thread is the caller's and has work to do after this.
                if (stopAsked) Thread.interrupted()
            }
        }

        /** Ends the script if it is executing, waiting no longer than [STOP_LIMIT], and every HTTP request it sends from now on. */
        fun stop() {
            stopAsked = true
            requests.cancel()
            try {
                // An evaluation that has not entered its world yet is not waited for: it sees that a stop was asked for.
                context?.interrupt(STOP_LIMIT)
            } catch (ignored: TimeoutException) {
                // The script did not end within the limit. Nothing more can be done to it from here.
            }
        }

        /** Throws the evaluation's world away. Called by the thread that evaluated, after it left the script. */
        fun close() {
            world?.close()
        }

        /**
         * Executes [script], which is the script's code or reads what it made, and gives the failure of a script
         * that threw, or null. Nothing is executed once a stop was asked for, and what a stopped script threw is
         * not a failure of its own.
         *
         * Only what the script did is its failure. An exception from the executor's side of the engine, which is
         * the read function and the engine's own code, and an error inside GraalJS, are thrown on as they are.
         */
        private inline fun guarded(script: () -> Unit): ScriptFailed? {
            if (stopAsked) return null
            return try {
                script()
                null
            } catch (thrown: PolyglotException) {
                when {
                    stopAsked -> null
                    thrown.isHostException -> (thrown.asHostException() as? ScriptApiFailure)?.failure ?: throw thrown.asHostException()
                    thrown.isInternalError -> throw thrown
                    else -> ScriptFailed(FailureCodes.SCRIPT_THREW, "${thrown.message}")
                }
            } catch (expectedWhenStopped: RuntimeException) {
                // An interrupt that lands while the set-up is being handed its host values leaves GraalJS as its
                // own exception for an interrupt, not wrapped as a PolyglotException and of a type only GraalJS
                // can name. Anything else that is not a PolyglotException is the engine's own, and is thrown on.
                if (stopAsked) null else throw expectedWhenStopped
            }
        }

        /** Makes [world] the one this evaluation's script is given, and gives what [SET_UP] gives back. */
        private fun setUp(world: Context): Value {
            val notBuilt = ProxyExecutable { (name) ->
                val message = "`${name.asString()}` is not built yet in Maestro 3"
                throw ScriptApiFailure(ScriptFailed(Maestro3FailureCodes.SCRIPT_API_NOT_BUILT, message))
            }
            val api = HttpApi(requests) { reference ->
                try {
                    readFile(scope, reference)
                } catch (thrown: CancellationException) {
                    cancelled = thrown
                    throw thrown
                }
            }
            val env = scope.env.entries.toList()
            val names = ProxyArray.fromList(env.map { it.key })
            val values = ProxyArray.fromList(env.map { it.value })
            return world.eval(SET_UP).execute(notBuilt, api, platformName(), names, values, kept.output, kept.copiedText)
        }

        private fun failed(message: String) = ScriptOutcome.Threw(ScriptFailed(FailureCodes.SCRIPT_THREW, message), console())

        private fun console(): List<String> {
            val text = printed.toString(Charsets.UTF_8)
            // Every print ends its line, so the last line break ends a line and does not start an empty one.
            return if (text.isEmpty()) emptyList() else text.removeSuffix("\n").lines()
        }
    }

    /**
     * Reads one script's value. Reading stops at the first thing that cannot be read to its end, which
     * [unreadable] then names: a list that contains itself, more than [MOST_ITEMS] items, or lists nested more
     * than [DEEPEST_LIST] deep. A script makes each of those for nothing, and reading it would cost the engine its
     * memory or its stack.
     *
     * @param isUndefined the world's function that tells `undefined` from `null`.
     */
    private class ValueReading(private val isUndefined: Value) {

        /** What the value was that could not be read, in words that follow "the script gave", or null. */
        var unreadable: String? = null
            private set

        /** How many items have been counted, over every list of the value. */
        private var items = 0L

        /**
         * What [value] is, by its own kind. Nothing is coerced. Null when it cannot be read to its end.
         *
         * @param inside the lists [value] is an item of, from the outermost in.
         */
        fun read(value: Value, inside: List<Value> = emptyList()): ScriptValue? = when {
            value.isString -> ScriptValue.Text(value.asString())
            value.isBoolean -> ScriptValue.Bool(value.asBoolean())
            value.isNumber ->
                if (value.fitsInDouble()) ScriptValue.Number(value.asDouble()) else ScriptValue.Other("a whole number too large to be read exactly")
            value.isNull -> if (isUndefined.execute(value).asBoolean()) ScriptValue.Undefined else ScriptValue.Null
            value.hasArrayElements() -> items(value, inside)?.let { ScriptValue.ListOf(it) }
            value.canExecute() -> ScriptValue.Other("a function")
            else -> ScriptValue.Other("an object")
        }

        /** The items of [list], or null when it or one of its items cannot be read to its end. The length is looked at before anything is made of it. */
        private fun items(list: Value, inside: List<Value>): List<ScriptValue>? {
            val size = list.arraySize
            items += size
            unreadable = when {
                inside.any { it == list } -> "a list that contains itself"
                inside.size >= DEEPEST_LIST -> "lists nested more than $DEEPEST_LIST deep"
                items > MOST_ITEMS -> "a list of more than $MOST_ITEMS items, or lists of more than that together"
                else -> null
            }
            if (unreadable != null) return null
            val read = ArrayList<ScriptValue>(size.toInt())
            for (index in 0 until size) read += read(list.getArrayElement(index), inside + list) ?: return null
            return read
        }
    }

    private companion object {
        const val JS = "js"

        /** The most items read of one script's value, over all its lists. */
        const val MOST_ITEMS = 100_000

        /** How many lists deep a script's value is read: a list in a list is two. */
        const val DEEPEST_LIST = 100

        /** How long a stop waits for the script to end. */
        val STOP_LIMIT: Duration = Duration.ofSeconds(2)

        /**
         * A JavaScript world with nothing of the host allowed: no file or socket, no Java class, no thread,
         * process or native code, no process env, and of a host object only the methods marked
         * [HostAccess.Export]. What a script prints goes to [printed].
         *
         * Looking up a Java class is refused by not being allowed: the builder is not told a rule for it. Telling
         * it one, even a rule that refuses every class, makes GraalJS give a script `Java`, `Packages` and the
         * names of Java's top packages.
         */
        fun sandboxed(engine: Engine, printed: OutputStream): Context = Context.newBuilder(JS)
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

        /**
         * Makes a new world into the one a script is given, and gives back the two things the engine asks of it
         * afterwards.
         *
         * It takes away the globals GraalJS gives that reach outside the script: the ones that load and evaluate
         * other code, the ones that print, and the one that tells about the engine. Then it adds what a script
         * is given: `output`, holding what the last evaluation left in it; `maestro`; `http`, the one host
         * object; `json`; and `faker` and `relativePoint`, which are there to say they are not built. Last come
         * the scope's variables. One with the name of something already there, which a script is given or
         * JavaScript itself has, is left out, so it does not take that away.
         *
         * A variable nobody declared reads as `undefined` and is not an error, so `NAME || "default"` works: the
         * global object's prototype says it has every name.
         *
         * `keep` gives what is carried to the next evaluation: the JSON text of `output` and the copied text.
         * `output` is what the global of that name holds when the script has ended, when that is an object and not
         * a list: a script can write `output = {...}`, as in 2.x. When it is anything else, or gone, `output` is
         * the object made here. The copied text is read from the `maestro` made here, whatever the script made of
         * the global. `keep` throws when `output` is not written as an object: as something else, or as nothing,
         * and says the same for both.
         */
        val SET_UP: Source = Source.newBuilder(
            JS,
            """
            (function (notBuilt, http, platform, names, values, kept, copiedText) {
                for (const name of ["load", "loadWithNewGlobal", "print", "printErr", "Graal"]) {
                    delete globalThis[name]
                }
                Object.setPrototypeOf(globalThis, new Proxy(Object.prototype, { has() { return true } }))
                const output = JSON.parse(kept)
                const maestro = { platform: platform, copiedText: copiedText }
                const world = globalThis
                const stringify = JSON.stringify
                const isList = Array.isArray
                globalThis.output = output
                globalThis.maestro = maestro
                globalThis.http = http
                globalThis.json = (text) => JSON.parse(text)
                globalThis.faker = new Proxy({}, { get() { notBuilt("faker") } })
                globalThis.relativePoint = () => notBuilt("relativePoint")
                const given = new Set(Object.getOwnPropertyNames(globalThis))
                for (let at = 0; at < names.length; at++) {
                    if (!given.has(names[at])) globalThis[names[at]] = values[at]
                }
                return {
                    isUndefined: (value) => value === undefined,
                    keep() {
                        const left = world.output
                        const text = stringify(typeof left === "object" && left !== null && !isList(left) ? left : output)
                        if (text === undefined || text[0] !== "{") throw new TypeError("it is not written as an object")
                        const copied = maestro.copiedText
                        return [text, typeof copied === "string" ? copied : null]
                    },
                }
            })
            """.trimIndent(),
            "set-up.js",
        ).buildLiteral()

        /**
         * A function that evaluates the text it is given and gives what its last statement gave. What the text
         * declares is gone when the function returns. It is made apart from [SET_UP], at the top of the world,
         * so the text it evaluates does not see what the set-up holds.
         */
        val EVALUATE: Source = Source.newBuilder(JS, "(function () { return eval(arguments[0]) })", "evaluate.js").buildLiteral()
    }
}
