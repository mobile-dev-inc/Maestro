package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.Absent
import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.PresentState
import dev.mobile.devicecore.prototype.api.SelectorWithState
import dev.mobile.devicecore.prototype.api.absent
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FlowInvalid
import java.util.IdentityHashMap

/** What came of evaluating something against a scope. */
internal sealed interface Evaluated<out T> {
    /** What the scripts that were evaluated printed, a line each. */
    val console: List<String>

    /** Every value was evaluated and fits its field. */
    data class Ok<T>(val value: T, override val console: List<String> = emptyList()) : Evaluated<T>

    /** A value could not be evaluated, or does not fit its field. */
    data class Bad(val failure: Failure, override val console: List<String> = emptyList()) : Evaluated<Nothing>
}

/**
 * One occurrence of a device command, with every value evaluated.
 *
 * @property step what to do on the device.
 * @property description the command described with its values filled in.
 * @property optional whether a failed expectation of this occurrence becomes a warning.
 */
internal class EvaluatedStep(val step: DeviceStep, val description: String, val optional: Boolean)

/**
 * A condition with its values evaluated: what is known without the device, and what the device is asked. It
 * holds when every part of it does.
 *
 * @property isTrue what the `true` key gave. A condition without the key has nothing there that can fail to hold.
 * @property looks what has to be seen on the device, in the order to look.
 */
internal class EvaluatedCondition(val isTrue: Boolean, val looks: List<DeviceStep>)

/**
 * One occurrence of a `runFlow`, with every value evaluated.
 *
 * @property condition the `when` key, or null when the flow does not give it.
 * @property env the variables the commands inside can read, beside those of the scope the `runFlow` is in.
 * @property description the command described with its values filled in.
 * @property optional whether a failed expectation inside this occurrence becomes a warning.
 */
internal class EvaluatedRunFlow(
    val condition: EvaluatedCondition?,
    val env: Map<String, String>,
    val description: String,
    val optional: Boolean,
)

/**
 * One occurrence of a `repeat`, with the values it has when the loop starts. Its `while` condition is not one
 * of them: it is evaluated again before every pass.
 *
 * @property times how many passes at most, or null when the flow does not give `times`.
 * @property description the command described with its values filled in.
 * @property optional whether a failed expectation inside this occurrence becomes a warning.
 */
internal class EvaluatedRepeat(val times: Int?, val description: String, val optional: Boolean)

/**
 * One occurrence of a `retry`, with every value evaluated.
 *
 * @property maxRetries how many more attempts there may be after the first.
 * @property description the command described with its values filled in.
 * @property optional whether a failed expectation this occurrence ends with becomes a warning.
 */
internal class EvaluatedRetry(val maxRetries: Int, val description: String, val optional: Boolean)

/**
 * One occurrence of a `runScript`, with every value evaluated.
 *
 * @property condition the `when` key, or null when the flow does not give it.
 * @property env the variables the script can read, beside those of the scope the `runScript` is in.
 * @property description the command described with its values filled in.
 * @property optional whether a failed expectation of this occurrence becomes a warning.
 */
internal class EvaluatedRunScript(
    val condition: EvaluatedCondition?,
    val env: Map<String, String>,
    val description: String,
    val optional: Boolean,
)

/**
 * Turns the fields of a command, as written, into values. It is the only code that reads an [Expr]. It knows
 * nothing of the device, of control flow or of files.
 *
 * A script is evaluated by [scripts], and what it gives goes through the one conversion table: the field's own
 * type for a field that is one script, and text for each script inside text.
 */
internal class Evaluator(private val scripts: Scripts) {

    /** The step [command] gives in [scope], with its description. Each field is evaluated once. */
    fun step(command: DeviceCommand, scope: Scope): Evaluated<EvaluatedStep> {
        val values = Values(scope)
        val step = when (command) {
            is TapOnCommand -> when (val target = command.target) {
                is ElementOrPoint.OnElement -> TapOnStep(values.waitedFor(target.element) { return it })
                is ElementOrPoint.AtPoint -> TapAtPointStep(values.of(target.point.at, "point") { return it })
            }
            is AssertVisibleCommand -> AssertVisibleStep(values.waitedFor(command.element) { return it })
            is InputTextCommand -> InputTextStep(values.of(command.text, "text") { return it })
            is LaunchAppCommand -> LaunchAppStep(command.appId?.let { app -> values.app(app) { return it } } ?: scope.appId)
            is TakeScreenshotCommand -> TakeScreenshotStep(values.of(command.fileName, "name") { return it })
        }
        val optional = values.common(command) { return it }
        return Evaluated.Ok(EvaluatedStep(step, describe(command, values), optional), values.printed)
    }

    /** The values of one occurrence of [command] in [scope]: its condition, its `env` and the keys every command takes. */
    fun runFlow(command: RunFlowCommand, scope: Scope): Evaluated<EvaluatedRunFlow> {
        val values = Values(scope)
        val condition = command.whenCondition?.let { written -> values.condition(written) { return it } }
        val env = values.variables(command.env) { return it }
        val optional = values.common(command) { return it }
        return Evaluated.Ok(EvaluatedRunFlow(condition, env, describe(command, values), optional), values.printed)
    }

    /** The values one occurrence of [command] has in [scope] when the loop starts. */
    fun repeat(command: RepeatCommand, scope: Scope): Evaluated<EvaluatedRepeat> {
        val values = Values(scope)
        val times = command.times?.let { written -> values.of(written, "times") { return it } }
        val optional = values.common(command) { return it }
        return Evaluated.Ok(EvaluatedRepeat(times, describe(command, values), optional), values.printed)
    }

    /** The values of one occurrence of [command] in [scope]. */
    fun retry(command: RetryCommand, scope: Scope): Evaluated<EvaluatedRetry> {
        val values = Values(scope)
        val maxRetries = values.of(command.maxRetries, "maxRetries") { return it }
        val optional = values.common(command) { return it }
        return Evaluated.Ok(EvaluatedRetry(maxRetries, describe(command, values), optional), values.printed)
    }

    /** The values of one occurrence of [command] in [scope]. */
    fun runScript(command: RunScriptCommand, scope: Scope): Evaluated<EvaluatedRunScript> {
        val values = Values(scope)
        val condition = command.whenCondition?.let { written -> values.condition(written) { return it } }
        val env = values.variables(command.env) { return it }
        val optional = values.common(command) { return it }
        return Evaluated.Ok(EvaluatedRunScript(condition, env, describe(command, values), optional), values.printed)
    }

    /** [condition] with its values as they are in [scope] now. */
    fun condition(condition: Condition, scope: Scope): Evaluated<EvaluatedCondition> {
        val values = Values(scope)
        return Evaluated.Ok(values.condition(condition) { return it }, values.printed)
    }

    /**
     * The values of an `env` map, evaluated in the order written. Each value reads the variables of [scope] and
     * the values written before it, which win there over a variable of the same name in [scope].
     *
     * @param onTop variables that win over both where a value reads them, as what the caller passed in wins
     * over the `env` of a flow file's header. They are not among the values given back.
     */
    fun variables(
        written: Map<String, Expr<String>>,
        scope: ScriptScope,
        onTop: Map<String, String> = emptyMap(),
    ): Evaluated<Map<String, String>> {
        val values = LinkedHashMap<String, String>()
        val printed = mutableListOf<String>()
        written.forEach { (name, expr) ->
            val value = headerValue(expr, name, scope.copy(env = scope.env + values + onTop))
            printed += value.console
            when (value) {
                is Evaluated.Ok -> values[name] = value.value
                is Evaluated.Bad -> return value.copy(console = printed.toList())
            }
        }
        return Evaluated.Ok(values, printed)
    }

    /** The value of one field of a command. */
    fun <T> value(expr: Expr<T>, key: String, scope: Scope): Evaluated<T> = headerValue(expr, key, scope.script)

    /** The value of one key of the flow's header, which is evaluated before there is a [Scope]. */
    fun <T> headerValue(expr: Expr<T>, key: String, scope: ScriptScope): Evaluated<T> = when (expr) {
        is Literal -> Evaluated.Ok(expr.value)
        is Script -> script(expr.source, expr.type, key, scope)
        is TextTemplate -> {
            // A template is an `Expr<String>`, so here `T` is `String` or a supertype of it.
            @Suppress("UNCHECKED_CAST")
            template(expr, key, scope) as Evaluated<T>
        }
    }

    /** The app the header's `appId` names, which is evaluated before there is a [Scope]. */
    fun appId(expr: Expr<String>, scope: ScriptScope): Evaluated<AppId> = when (val text = headerValue(expr, APP_ID, scope)) {
        is Evaluated.Bad -> text
        is Evaluated.Ok -> {
            val blank = blankApp(text.value)
            if (blank == null) Evaluated.Ok(AppId(text.value), text.console) else Evaluated.Bad(blank, text.console)
        }
    }

    /**
     * Why [text] names no app, or null when it names one. Text that several scripts put together is known to be
     * blank only once it is whole, so it is refused here and not by the type of any one script.
     */
    private fun blankApp(text: String): FlowInvalid? {
        val given = ScriptValue.Text(text)
        return when (val parsed = NonBlankTextType.from(given)) {
            is Parsed.Ok -> null
            is Parsed.Bad ->
                FlowInvalid(Maestro3FailureCodes.VALUE_INVALID, valueInvalidMessage(APP_ID, NonBlankTextType, null, given, parsed))
        }
    }

    /** What the script [source] gives, as a [type]. A script that threw gives the engine's own failure. */
    private fun <T> script(source: String, type: ValueType<T>, key: String, scope: ScriptScope): Evaluated<T> =
        when (val outcome = scripts.evaluate(source, scope)) {
            is ScriptOutcome.Threw -> Evaluated.Bad(outcome.failure, outcome.console)
            is ScriptOutcome.Returned -> when (val parsed = type.from(outcome.value)) {
                is Parsed.Ok -> Evaluated.Ok(parsed.value, outcome.console)
                is Parsed.Bad -> {
                    val message = valueInvalidMessage(key, type, source, outcome.value, parsed)
                    Evaluated.Bad(FlowInvalid(Maestro3FailureCodes.VALUE_INVALID, message), outcome.console)
                }
            }
        }

    /** The text of [template], each script in it evaluated in the order written and put in as text. */
    private fun template(template: TextTemplate, key: String, scope: ScriptScope): Evaluated<String> {
        val text = StringBuilder()
        val printed = mutableListOf<String>()
        template.parts.forEach { part ->
            when (part) {
                is TextTemplate.Part.Text -> text.append(part.text)
                is TextTemplate.Part.Code -> when (val given = script(part.source, TextType, key, scope)) {
                    is Evaluated.Ok -> {
                        text.append(given.value)
                        printed += given.console
                    }
                    is Evaluated.Bad -> return given.copy(console = printed + given.console)
                }
            }
        }
        return Evaluated.Ok(text.toString(), printed)
    }

    /**
     * The values of one step. It keeps each one it evaluates, so the step's description shows the value the
     * step uses and no field is evaluated twice.
     */
    private inner class Values(private val scope: Scope) : Shown {
        private val evaluated = IdentityHashMap<Expr<*>, Any?>()
        private val console = mutableListOf<String>()

        /** What the step's scripts have printed so far, a line each. */
        val printed: List<String> get() = console.toList()

        override val flowApp: String get() = scope.appId.value

        /** The value of [expr], or [bad] with why it has none and with what the step's scripts printed up to there. */
        inline fun <T> of(expr: Expr<T>, key: String, bad: (Evaluated.Bad) -> Nothing): T =
            kept(value(expr, key, scope), bad).also { evaluated[expr] = it }

        /** The values of the `env` map [written], or [bad] with why one of them has none. */
        inline fun variables(written: Map<String, Expr<String>>, bad: (Evaluated.Bad) -> Nothing): Map<String, String> =
            kept(variables(written, scope.script), bad)

        /** What [result] gives, with what its scripts printed added to what the step has printed. */
        private inline fun <T> kept(result: Evaluated<T>, bad: (Evaluated.Bad) -> Nothing): T {
            console += result.console
            return when (result) {
                is Evaluated.Ok -> result.value
                is Evaluated.Bad -> bad(result.copy(console = printed))
            }
        }

        /** The keys every command takes. It gives whether [command] is optional. */
        inline fun common(command: FlowCommand, bad: (Evaluated.Bad) -> Nothing): Boolean {
            val optional = of(command.common.optional, "optional", bad)
            command.common.description?.let { of(it, "description", bad) }
            return optional
        }

        /** [condition] with its values evaluated, every key of its elements included. */
        inline fun condition(condition: Condition, bad: (Evaluated.Bad) -> Nothing): EvaluatedCondition {
            val looks = listOfNotNull(
                condition.visible?.let { AssertVisibleStep(waitedFor(it, bad)) },
                condition.notVisible?.let { AssertNotVisibleStep(goneWithin(it, bad)) },
            )
            return EvaluatedCondition(condition.isTrue?.let { of(it, "true", bad) } ?: true, looks)
        }

        /** [element] as one that has to be off screen, waited for as long as it says. Every key of it is evaluated. */
        inline fun goneWithin(element: Element, bad: (Evaluated.Bad) -> Nothing): SelectorWithState<Absent> {
            val present = waitedFor(element, bad)
            return present.selector.absent(present.withinMs)
        }

        /** The app [expr] names, or [bad] with why it names none. */
        inline fun app(expr: Expr<String>, bad: (Evaluated.Bad) -> Nothing): AppId {
            val text = of(expr, APP_ID, bad)
            return blankApp(text)?.let { bad(Evaluated.Bad(it, printed)) } ?: AppId(text)
        }

        inline fun waitedFor(element: Element, bad: (Evaluated.Bad) -> Nothing): SelectorWithState<PresentState> {
            val selector = element.selector
            return element(
                text = selector.text?.let { of(it, "text", bad) },
                visibleText = selector.visibleText?.let { of(it, "visibleText", bad) },
                accessibilityLabel = selector.accessibilityLabel?.let { of(it, "accessibilityLabel", bad) },
                placeholder = selector.placeholder?.let { of(it, "placeholder", bad) },
                id = selector.id?.let { of(it, "id", bad) },
                timeoutMs = of(element.timeout, "timeout", bad),
                stable = of(element.stable, "stable", bad),
            )
        }

        /** A description shows only fields of its own step, and [Evaluator.step] has evaluated every one by then. */
        override fun <T> of(expr: Expr<T>, render: (T) -> String): String {
            @Suppress("UNCHECKED_CAST") // What is kept for an `Expr<T>` is the `T` it was evaluated to.
            return render(evaluated.getValue(expr) as T)
        }
    }
}

private const val APP_ID = "appId"
