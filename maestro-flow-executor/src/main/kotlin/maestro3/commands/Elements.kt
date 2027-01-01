package maestro.flowexecutor.maestro3.commands

import dev.mobile.devicecore.prototype.api.Match
import dev.mobile.devicecore.prototype.api.PresentState
import dev.mobile.devicecore.prototype.api.Ratio
import dev.mobile.devicecore.prototype.api.ScreenPoint
import dev.mobile.devicecore.prototype.api.Selector
import dev.mobile.devicecore.prototype.api.SelectorWithState
import dev.mobile.devicecore.prototype.api.TextSource
import dev.mobile.devicecore.prototype.api.still
import dev.mobile.devicecore.prototype.api.visible

/**
 * Which element, as written. Every key that is set has to match. Evaluated, it is device-core's [Selector].
 *
 * @property text matches the shown text, the accessibility label or the placeholder.
 * @property visibleText matches the shown text only.
 * @property accessibilityLabel matches the accessibility label only.
 * @property placeholder matches the placeholder only.
 * @property id matches the element's id.
 */
internal data class ElementSelector(
    val text: Expr<String>?,
    val visibleText: Expr<String>?,
    val accessibilityLabel: Expr<String>?,
    val placeholder: Expr<String>?,
    val id: Expr<String>?,
)

/**
 * An element and how to wait for it, as written. Evaluated, it is device-core's [SelectorWithState].
 *
 * @property timeout how long to wait for the element, in milliseconds.
 * @property stable whether the element has to stop moving.
 */
internal data class Element(val selector: ElementSelector, val timeout: Expr<Long>, val stable: Expr<Boolean>)

/** A point on the screen, as written. Evaluated, it is device-core's [ScreenPoint]. */
internal data class Point(val at: Expr<ScreenPoint>)

/** What a command such as `tapOn` acts on. */
internal sealed interface ElementOrPoint {
    /** The command acts on an element. */
    data class OnElement(val element: Element) : ElementOrPoint

    /** The command acts on a place on the screen. */
    data class AtPoint(val point: Point) : ElementOrPoint
}

/**
 * What has to hold for a command to execute, or for a loop to go on. Every part that is set has to hold.
 *
 * @property visible an element that has to be on screen.
 * @property notVisible an element that has to be off screen.
 * @property isTrue the `true:` key.
 */
internal data class Condition(val visible: Element?, val notVisible: Element?, val isTrue: Expr<Boolean>?)

/**
 * The device-core selector for the keys given. Every text key is a pattern and ignores case. Several keys
 * combine so that all of them have to match.
 *
 * @throws IllegalArgumentException when no key is given.
 */
internal fun selector(
    text: String? = null,
    visibleText: String? = null,
    accessibilityLabel: String? = null,
    placeholder: String? = null,
    id: String? = null,
): Selector {
    val keys = listOfNotNull(
        text?.let { pattern -> Selector.AnyOf(EVERY_TEXT_SOURCE.map { shown(pattern, it) }) },
        visibleText?.let { shown(it, TextSource.TEXT) },
        accessibilityLabel?.let { shown(it, TextSource.LABEL) },
        placeholder?.let { shown(it, TextSource.PLACEHOLDER) },
        id?.let { Selector.Id(it, Match.PATTERN, ignoreCase = true) },
    )
    require(keys.isNotEmpty()) { "a selector needs at least one key" }
    return keys.singleOrNull() ?: Selector.All(keys)
}

/** The selector for the keys given, with how long to wait for the element and whether it has to stop moving. */
internal fun element(
    text: String? = null,
    visibleText: String? = null,
    accessibilityLabel: String? = null,
    placeholder: String? = null,
    id: String? = null,
    timeoutMs: Long = Defaults.ELEMENT_TIMEOUT_MS,
    stable: Boolean = Defaults.ELEMENT_STABLE,
): SelectorWithState<PresentState> {
    val selector = selector(text, visibleText, accessibilityLabel, placeholder, id)
    return if (stable) selector.still(timeoutMs) else selector.visible(timeoutMs)
}

/** The point that is [xPercent] of the way across the screen and [yPercent] of the way down. */
internal fun point(xPercent: Double, yPercent: Double): ScreenPoint =
    ScreenPoint(Ratio(xPercent / PERCENT), Ratio(yPercent / PERCENT))

private fun shown(pattern: String, source: TextSource): Selector =
    Selector.Text(pattern, Match.PATTERN, ignoreCase = true, source = source)

/** What `text` looks in. Listed by name, so a source device-core adds later does not widen `text` unasked. */
private val EVERY_TEXT_SOURCE = listOf(TextSource.TEXT, TextSource.LABEL, TextSource.PLACEHOLDER)

private const val PERCENT = 100.0
