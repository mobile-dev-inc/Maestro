package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.maestro3.commands.BoolType
import maestro.flowexecutor.maestro3.commands.CommonKeys
import maestro.flowexecutor.maestro3.commands.Condition
import maestro.flowexecutor.maestro3.commands.Defaults
import maestro.flowexecutor.maestro3.commands.Element
import maestro.flowexecutor.maestro3.commands.ElementOrPoint
import maestro.flowexecutor.maestro3.commands.ElementSelector
import maestro.flowexecutor.maestro3.commands.Expr
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowToRun
import maestro.flowexecutor.maestro3.commands.Literal
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.MillisType
import maestro.flowexecutor.maestro3.commands.NonBlankTextType
import maestro.flowexecutor.maestro3.commands.Parsed
import maestro.flowexecutor.maestro3.commands.Point
import maestro.flowexecutor.maestro3.commands.PointType
import maestro.flowexecutor.maestro3.commands.Script
import maestro.flowexecutor.maestro3.commands.ScriptFile
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.SourceRange
import maestro.flowexecutor.maestro3.commands.SubflowRef
import maestro.flowexecutor.maestro3.commands.TextTemplate
import maestro.flowexecutor.maestro3.commands.TextTemplate.Part
import maestro.flowexecutor.maestro3.commands.TextType
import maestro.flowexecutor.maestro3.commands.ValueType
import maestro.flowexecutor.maestro3.commands.valueInvalidMessage
import java.nio.file.Path

/**
 * The shared field decoders, over the keys written at one place in a flow: under a command, in the header,
 * under a condition, or under an element of a condition. They are the only way a key is read. A decoder claims
 * the keys it reads, and [reportUnclaimed] makes a problem of every key nothing claimed.
 *
 * A decoder can only read a key the place declares, so the declarations are the one list of a command's keys.
 *
 * @param owner what the keys are written under, as a message names it.
 * @param declared every key that can be written under the command, at this place or deeper.
 * @param entries the keys as written.
 * @param at the whole of what the keys are written under.
 * @param removedKeys each key that was taken here in 2.x and is no more, with what the problem says of it.
 * @param laterKeys the keys of 3.0 that are not built yet here.
 */
@Suppress("TooManyFunctions") // One function per shared field decoder.
internal class FieldDecoders(
    private val decoding: Decoding,
    private val owner: String,
    private val declared: List<KeySpec>,
    private val entries: List<Pair<PositionedValue, Positioned>>,
    private val at: Positioned,
    removedKeys: Map<String, String> = emptyMap(),
    laterKeys: Set<String> = emptySet(),
) {
    private val claimed = LinkedHashSet<String>()
    private val removedKeys = removedKeys.toMutableMap()
    private val laterKeys = laterKeys.toMutableSet()

    /** The lines the keys' owner takes up. */
    val range: SourceRange get() = SourceRange(at.at.file, at.at.line, at.endLine)

    /** Records a problem with these keys, at [where]. */
    fun problem(message: String, where: Positioned = at, code: String = FailureCodes.FLOW_INVALID) =
        decoding.problem(message, where.at, code)

    /** A problem for every key written here that no decoder claimed. */
    fun reportUnclaimed() {
        entries.filterNot { (key, _) -> key.written in claimed }.forEach { (key, _) ->
            val name = key.written
            val removed = removedKeys[name]
            when {
                removed != null -> problem("`$name` $removed", key)
                name in laterKeys -> problem("`$name` is not built yet", key, Maestro3DiagnosticCodes.KEY_NOT_BUILT)
                else -> problem("$owner has no `$name`. It takes: ${claimed.joinToString(", ")}", key)
            }
        }
    }

    /**
     * The value of the key [name], which takes text: a literal, one script, or text with scripts inside it.
     *
     * @param type which text the key takes: any, or text that must not be blank.
     */
    fun text(name: String, type: ValueType<String> = TextType): Expr<String>? {
        val node = take(name, type) ?: return null
        return expr(node, name, type) { TextTemplate(it, node.at) }
    }

    /** The value of the key [name]: a literal that fits [type], or one script. */
    fun <T> typed(name: String, type: ValueType<T>): Expr<T>? {
        val node = take(name, type) ?: return null
        return expr(node, name, type, template = null)
    }

    /** [text], for a key the command cannot do without. */
    fun requiredText(name: String): Expr<String>? = text(needed(name))

    /** [typed], for a key the command cannot do without. */
    fun <T> required(name: String, type: ValueType<T>): Expr<T>? = typed(needed(name), type)

    /** A problem when neither the key [one] nor the key [other] is written. */
    fun needsOneOf(one: String, other: String) {
        if (!wrote(one) && !wrote(other)) problem("$owner needs `$one` or `$other`")
    }

    /** `optional` and `description`, which every command takes. */
    fun common(): CommonKeys = CommonKeys(typed("optional", BoolType) ?: Literal(false), text("description"))

    /** What a command acts on: an element, by the keys of one, or a point. */
    fun elementOrPoint(): ElementOrPoint? {
        val pointKey = declared.single { it.type === PointType }.name
        if (!wrote(pointKey)) {
            claimed += pointKey
            val missing = "$owner needs an element or a point"
            return element(Defaults.ELEMENT_TIMEOUT_MS, Defaults.ELEMENT_STABLE, missing)?.let { ElementOrPoint.OnElement(it) }
        }
        declared.filter { it.owner == KeyOwner.Selector || it.owner == KeyOwner.Element }.forEach { key ->
            val why = if (key.owner == KeyOwner.Selector) {
                "`${key.name}` says which element, and cannot be combined with `$pointKey`: $owner takes an element or a point"
            } else {
                "a point has no `${key.name}`"
            }
            take(key.name)?.let { problem(why, it) }
        }
        return typed(pointKey, PointType)?.let { ElementOrPoint.AtPoint(Point(it)) }
    }

    /**
     * An element: which one, and how to wait for it.
     *
     * @param timeoutMs how long it is waited for when the flow does not say.
     * @param stable whether it has to stop moving when the flow does not say.
     * @param missing the problem when none of the keys that say which element is written.
     */
    fun element(timeoutMs: Long, stable: Boolean, missing: String? = null): Element? {
        val selector = selector(missing)
        val timeout = typed("timeout", MillisType) ?: Literal(timeoutMs)
        val isStable = typed("stable", BoolType) ?: Literal(stable)
        return selector?.let { Element(it, timeout, isStable) }
    }

    private fun selector(missing: String?): ElementSelector? {
        laterKeys += CommandSpecs.notBuiltKeys[CommandSpecs.EVERY_SELECTOR].orEmpty()
        CommandSpecs.removedSelectorKeys.forEach { (key, says) -> removedKeys.putIfAbsent(key, says) }
        val selector = ElementSelector(
            text = text("text"),
            visibleText = text("visibleText"),
            accessibilityLabel = text("accessibilityLabel"),
            placeholder = text("placeholder"),
            id = text("id"),
        )
        val whichOne = declared.filter { it.owner == KeyOwner.Selector }.map { it.name }
        if (whichOne.none(::wrote)) {
            problem(missing ?: "$owner needs one of ${whichOne.joinToString(", ") { "`$it`" }}")
            return null
        }
        return selector
    }

    /**
     * What has to hold, under the key [name], or null when the key is not written. An element in a condition is
     * looked for once unless the flow says how long to wait.
     */
    fun condition(name: String): Condition? {
        val node = take(name) ?: return null
        val parts = declared.filter { it.owner == KeyOwner.Condition }.joinToString(", ") { "`${it.name}`" }
        if (node !is PositionedMap || node.entries.isEmpty()) {
            problem("`$name` needs one of $parts", node)
            return null
        }
        val inside = under(name, node.entries, node, CommandSpecs.notBuiltKeys[CommandSpecs.EVERY_CONDITION].orEmpty())
        val condition = Condition(
            visible = inside.conditionElement("visible"),
            notVisible = inside.conditionElement("notVisible"),
            isTrue = inside.typed("true", BoolType),
        )
        inside.reportUnclaimed()
        return condition
    }

    private fun conditionElement(name: String): Element? {
        val node = take(name) ?: return null
        val entries = longForm(node, main = "text", point = null)
        if (entries == null) {
            problem("`$name` takes an element", node)
            return null
        }
        val inside = under(name, entries, node, laterKeys = emptySet())
        val element = inside.element(Defaults.CONDITION_TIMEOUT_MS, Defaults.CONDITION_STABLE)
        inside.reportUnclaimed()
        return element
    }

    /**
     * What a `runFlow` executes: the flow file under the key [file], or the commands under the key [commands].
     * The file's path is resolved from the flow that writes it and is not checked or read here.
     */
    fun flowToRun(file: String, commands: String): FlowToRun? {
        val inFile = path(file)
        val inline = commands(commands)
        return when {
            wrote(file) && wrote(commands) -> {
                problem("$owner takes a file or `$commands`, not both")
                null
            }
            wrote(file) -> inFile?.let { (written, path) -> FlowToRun.InFile(SubflowRef(path, written)) }
            wrote(commands) -> inline?.let { FlowToRun.Inline(it) }
            else -> {
                problem("$owner needs a file or `$commands`")
                null
            }
        }
    }

    /**
     * The script file under the key [name]. Its path is resolved from the flow that writes it and is not checked
     * here, and the file is not read: its text is empty until the loader links the flow.
     */
    fun scriptFile(name: String): ScriptFile? =
        path(needed(name))?.let { (written, path) -> ScriptFile(path, written, source = "", mentioningFile = decoding.mentioning(path)) }

    /** The path under the key [name], as written and resolved from the flow file. A path is never a script. */
    private fun path(name: String): Pair<String, Path>? {
        val node = take(name) ?: return null
        val written = plain(node, name, TextType) ?: return null
        if (partsOf(written).any { it is Part.Code }) {
            problem("a file path is read when the flow loads, so `$name` cannot be a script", node)
            return null
        }
        return written to decoding.file.resolveSibling(written).normalize()
    }

    /** The variables under the key [name], each a name and text. */
    fun variables(name: String): Map<String, Expr<String>> {
        val node = take(name) ?: return emptyMap()
        if (node !is PositionedMap) {
            problem("`$name` takes a map of names to values", node)
            return emptyMap()
        }
        return node.entries.mapNotNull { (key, entry) ->
            expr(entry, key.written, TextType) { TextTemplate(it, entry.at) }?.let { key.written to it }
        }.toMap()
    }

    /** The commands under the key [name], or null when the key is not written. */
    fun commands(name: String): List<FlowCommand>? {
        val node = take(name) ?: return null
        if (node !is PositionedList) {
            problem("`$name` takes a list of commands", node)
            return null
        }
        return decoding.commands(node)
    }

    /** [commands], for a key the command cannot do without. */
    fun requiredCommands(name: String): List<FlowCommand>? = commands(needed(name))

    /** The text of the key [name], kept as written: a script in it is not a script. */
    fun plainText(name: String): String? = take(name)?.let { plain(it, name, TextType) }

    /** The texts in the list under the key [name], each kept as written. */
    fun plainTexts(name: String): List<String> {
        val node = take(name) ?: return emptyList()
        if (node !is PositionedList) {
            problem("`$name` takes a list", node)
            return emptyList()
        }
        return node.items.mapNotNull { plain(it, name, TextType) }
    }

    private fun wrote(name: String): Boolean = entries.any { (key, _) -> key.written == name }

    /** The decoders for the keys written under the key [name] of these. */
    private fun under(name: String, entries: List<Pair<PositionedValue, Positioned>>, at: Positioned, laterKeys: Set<String>) =
        FieldDecoders(decoding, "`$name`", declared, entries, at, laterKeys = laterKeys)

    /** [name], with a problem when the key is not written. */
    private fun needed(name: String): String {
        if (!wrote(name)) problem("$owner needs `$name`")
        return name
    }

    /** What is written for the key [name], which this claims. A decoder may only ask for a key that is declared. */
    private fun take(name: String, type: ValueType<*>? = null): Positioned? {
        val key = declared.firstOrNull { it.name == name } ?: error("$owner does not declare the key `$name`")
        check(type == null || key.type === type) {
            "$owner declares `$name` as ${key.type?.takes}, and it is read as ${type?.takes}"
        }
        claimed += name
        return entries.firstOrNull { (written, _) -> written.written == name }?.second
    }

    private fun <T> expr(node: Positioned, name: String, type: ValueType<T>, template: ((List<Part>) -> Expr<T>)?): Expr<T>? {
        val written = (node as? PositionedValue)?.scalar as? ScriptValue.Text
        val parts = written?.let { (text) -> partsOf(text) }.orEmpty()
        val scripts = parts.filterIsInstance<Part.Code>()
        scripts.forEach { (script) ->
            decoding.scriptSyntax.syntaxError(script)?.let {
                problem("`\${$script}` is not JavaScript that can be read: $it", node)
            }
        }
        return when {
            scripts.isEmpty() -> plain(node, name, type)?.let { Literal(it) }
            parts.size == 1 -> scripts.single().let { (script) -> Script(script, type, node.at) }
            template != null -> template(parts)
            else -> {
                val write = multiplied(parts)?.let { ": write `$it`" }.orEmpty()
                problem("`$name` takes ${type.takes}, so a script has to be the whole value$write", node)
                null
            }
        }
    }

    /** What is written at [node], as a [type], with nothing in it read as a script. */
    private fun <T> plain(node: Positioned, name: String, type: ValueType<T>): T? {
        val given = if (type === TextType || type === NonBlankTextType) textAsWritten(node) else scriptValue(node)
        return when (val parsed = type.from(given)) {
            is Parsed.Ok -> parsed.let { (fits) -> fits }
            is Parsed.Bad -> {
                val why = if (type === PointType && node is PositionedValue) POINT_AS_TEXT else parsed.message
                problem("${valueInvalidMessage(name, type, null, given)}: $why", node, Maestro3FailureCodes.VALUE_INVALID)
                null
            }
        }
    }

    private companion object {
        const val POINT_AS_TEXT = "write a list of two percentages, [\"50%\", \"50%\"]"
    }
}

/**
 * The keys [node] stands for, with its shorthand written out: a map is its own keys, a bare value is the key
 * [main], and a bare list is the key [point]. Null when [node] is a shorthand its owner does not have.
 */
internal fun longForm(node: Positioned, main: String?, point: String?): List<Pair<PositionedValue, Positioned>>? {
    val standsFor = when (node) {
        is PositionedMap -> return node.entries
        is PositionedValue -> main
        is PositionedList -> point
    }
    return standsFor?.let { listOf(PositionedValue(ScriptValue.Text(it), it, node.at, node.at.line) to node) }
}

/**
 * What is written at [node], for a field that takes text. A number or a boolean is the text the flow writes, so
 * `007` stays `007` and `1.50` stays `1.50`. Only what a script gives goes through the conversion table.
 */
private fun textAsWritten(node: Positioned): ScriptValue =
    if (node is PositionedValue && (node.scalar is ScriptValue.Number || node.scalar is ScriptValue.Bool)) {
        ScriptValue.Text(node.written)
    } else {
        scriptValue(node)
    }

private fun scriptValue(node: Positioned): ScriptValue = when (node) {
    is PositionedValue -> node.scalar
    is PositionedList -> ScriptValue.ListOf(node.items.map(::scriptValue))
    is PositionedMap -> ScriptValue.Other("a map")
}

/** [text] as the text and the scripts in it, in the order written. A `${` that is never closed is text. */
private fun partsOf(text: String): List<Part> {
    val open = text.indexOf("\${")
    val close = if (open < 0) -1 else closingBrace(text, from = open + 2)
    if (close < 0) return listOfNotNull(text.takeIf { it.isNotEmpty() }?.let { Part.Text(it) })
    val before = listOfNotNull(text.substring(0, open).takeIf { it.isNotEmpty() }?.let { Part.Text(it) })
    return before + Part.Code(text.substring(open + 2, close)) + partsOf(text.substring(close + 1))
}

/** Where the brace that closes a script is, counting the braces the script itself opens, or -1. */
private fun closingBrace(text: String, from: Int): Int {
    var depth = 0
    for (index in from until text.length) {
        when (text[index]) {
            '{' -> depth++
            '}' -> if (depth == 0) return index else depth--
        }
    }
    return -1
}

/** `${S}000` as `${S * 1000}`: one script with only zeros after it, which 2.x joined up and read as a number. */
private fun multiplied(parts: List<Part>): String? {
    val script = parts.firstOrNull() as? Part.Code
    val zeros = (parts.lastOrNull() as? Part.Text)?.text.orEmpty()
    val joinedUp = parts.size == 2 && zeros.isNotEmpty() && zeros.all { it == '0' }
    return script.takeIf { joinedUp }?.let { (code) -> "\${$code * 1$zeros}" }
}
