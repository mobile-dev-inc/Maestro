package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.AppId
import dev.mobile.devicecore.prototype.api.PresentState
import dev.mobile.devicecore.prototype.api.SelectorWithState
import maestro.flowexecutor.contract.Failure
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.contract.InternalError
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
 */
internal class EvaluatedStep(val step: DeviceStep, val description: String)

/**
 * Turns the fields of a command, as written, into values. It is the only code that reads an [Expr]. It knows
 * nothing of the device, of control flow or of files.
 *
 * Not built yet: a field with a script in it has no value.
 */
internal class Evaluator {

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
            is LaunchAppCommand -> {
                val named = command.appId?.let { app -> values.of(app, "appId") { return it } }
                LaunchAppStep(named?.let(::AppId) ?: scope.appId)
            }
            is TakeScreenshotCommand -> TakeScreenshotStep(values.of(command.fileName, "name") { return it })
        }
        command.common.description?.let { description -> values.of(description, "description") { return it } }
        return Evaluated.Ok(EvaluatedStep(step, describe(command, values)))
    }

    /** The value of one field of a command. */
    fun <T> value(expr: Expr<T>, key: String, scope: Scope): Evaluated<T> = headerValue(expr, key, scope.script)

    /** The value of one key of the flow's header, which is evaluated before there is a [Scope]. */
    @Suppress("UnusedParameter") // Not built yet: a script is what reads the scope.
    fun <T> headerValue(expr: Expr<T>, key: String, scope: ScriptScope): Evaluated<T> = when (expr) {
        is Literal -> Evaluated.Ok(expr.value)
        is Script, is TextTemplate ->
            Evaluated.Bad(InternalError(FailureCodes.INTERNAL_ERROR, "Scripts in values are not built, so `$key` has no value"))
    }

    /**
     * The values of one step. It keeps each one it evaluates, so the step's description shows the value the
     * step uses and no field is evaluated twice.
     */
    private inner class Values(private val scope: Scope) : Shown {
        private val evaluated = IdentityHashMap<Expr<*>, Any?>()

        override val flowApp: String get() = scope.appId.value

        /** The value of [expr], or [bad] with why it has none. */
        inline fun <T> of(expr: Expr<T>, key: String, bad: (Evaluated.Bad) -> Nothing): T =
            when (val result = value(expr, key, scope)) {
                is Evaluated.Ok -> result.value.also { evaluated[expr] = it }
                is Evaluated.Bad -> bad(result)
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
