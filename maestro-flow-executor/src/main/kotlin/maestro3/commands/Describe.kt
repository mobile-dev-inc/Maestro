@file:Suppress("MatchingDeclarationName") // The file is named for what it does, as the design's file layout names it.

package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.ScreenPoint
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Where a description gets the text of a field from: the flow as written, or the values a step evaluated.
 * Either way the description is put together by the one function, [describe].
 */
internal interface Shown {
    /** The app a `launchApp` that names none starts. Null as written, where nothing is filled in. */
    val flowApp: String?

    /** The text of one field: its value as [render] writes it or, as written, the script in its place. */
    fun <T> of(expr: Expr<T>, render: (T) -> String): String
}

/** A command as the flow writes it, with nothing evaluated: a script shows as its `${...}`. */
internal fun describeAsWritten(command: FlowCommand): String = describe(command, AsWritten)

/** The header's `appId` as the flow writes it, or null when the flow names no app. */
internal fun appIdAsWritten(header: FlowHeader): String? = header.appId?.let { AsWritten.of(it, ::bare) }

/**
 * What to call a command: its `description` key when it has one, and else its name and its main argument.
 *
 * An element matched by `text` alone is the text in quotes, and any other element is its keys. A point is its
 * two parts. How long an element is waited for is not part of it.
 */
internal fun describe(command: FlowCommand, shown: Shown): String =
    command.common.description?.let { shown.of(it, ::bare) }
        ?: listOfNotNull(command.name, argument(command, shown)).joinToString(" ")

private fun argument(command: FlowCommand, shown: Shown): String? = when (command) {
    is DeviceCommand -> deviceArgument(command, shown)
    is ControlCommand -> controlArgument(command, shown)
}

private fun deviceArgument(command: DeviceCommand, shown: Shown): String? = when (command) {
    is TapOnCommand -> when (val target = command.target) {
        is ElementOrPoint.OnElement -> element(target.element.selector, shown)
        is ElementOrPoint.AtPoint -> shown.of(target.point.at, ::percentages)
    }
    is AssertVisibleCommand -> element(command.element.selector, shown)
    is InputTextCommand -> shown.of(command.text, ::quoted)
    is LaunchAppCommand -> command.appId?.let { shown.of(it, ::bare) } ?: shown.flowApp
    is TakeScreenshotCommand -> shown.of(command.fileName, ::bare)
}

private fun controlArgument(command: ControlCommand, shown: Shown): String = when (command) {
    is RunFlowCommand -> when (val flow = command.flow) {
        is FlowToRun.InFile -> flow.file.written
        is FlowToRun.Inline -> "(inline)"
    }
    is RunScriptCommand -> command.script.written
    is RepeatCommand -> listOfNotNull(
        command.times?.let { "${shown.of(it, Int::toString)} times" },
        command.whileCondition?.let { "while" },
    ).joinToString(" ")
    is RetryCommand -> "up to ${shown.of(command.maxRetries, Int::toString)} times"
}

private fun element(selector: ElementSelector, shown: Shown): String {
    val keys = listOfNotNull(
        selector.id?.let { "id" to it },
        selector.text?.let { TEXT_KEY to it },
        selector.visibleText?.let { "visibleText" to it },
        selector.accessibilityLabel?.let { "accessibilityLabel" to it },
        selector.placeholder?.let { "placeholder" to it },
    )
    val textAlone = keys.singleOrNull()?.takeIf { (key, _) -> key == TEXT_KEY }
    return textAlone?.let { (_, text) -> shown.of(text, ::quoted) }
        ?: keys.joinToString(", ") { (key, text) -> "$key: ${shown.of(text, ::bare)}" }
}

private fun bare(text: String): String = text

private fun quoted(text: String): String = "\"$text\""

private fun percentages(point: ScreenPoint): String = "${percentage(point.x.fraction)},${percentage(point.y.fraction)}"

/** A part of a point as the flow writes one, `12.5%`. The rounding takes off what dividing by 100 left behind. */
private fun percentage(fraction: Double): String =
    BigDecimal(fraction * PERCENT).setScale(PERCENT_DECIMALS, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString() + "%"

private fun code(source: String): String = "\${$source}"

/** A field as the flow writes it. */
private object AsWritten : Shown {
    override val flowApp: String? get() = null

    override fun <T> of(expr: Expr<T>, render: (T) -> String): String = when (expr) {
        is Literal -> render(expr.value)
        is Script -> code(expr.source)
        is TextTemplate -> {
            // A template is an `Expr<String>`, so here `T` is `String` or a supertype of it and `render` takes text.
            @Suppress("UNCHECKED_CAST")
            (render as (String) -> String)(expr.parts.joinToString("", transform = ::written))
        }
    }

    private fun written(part: TextTemplate.Part): String = when (part) {
        is TextTemplate.Part.Text -> part.text
        is TextTemplate.Part.Code -> code(part.source)
    }
}

private const val TEXT_KEY = "text"
private const val PERCENT = 100.0
private const val PERCENT_DECIMALS = 6
