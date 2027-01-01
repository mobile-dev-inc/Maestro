package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.FailureCodes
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

/**
 * The shared field decoders, over the keys written at one place in a flow: under a command, in the header,
 * under a condition, or under an element of a condition. They are the only way a key is read. A decoder claims
 * the key it reads, and [reportUnclaimed] makes a diagnostic of every key written that nothing claimed.
 *
 * A decoder is handed the declared key, which carries its name and its type, and a key declared for another
 * place is refused, so it cannot read a key the place does not declare.
 *
 * @param owner what the keys are written under, as a message names it.
 * @param keys the keys that can be written at this place.
 * @param entries the keys as written.
 * @param at the whole of what the keys are written under.
 * @param withoutElement what to say of the owner when a key of an element is written here and the place takes
 * none, or null to say only that it has no such key.
 */
@Suppress("TooManyFunctions") // One function per shared field decoder.
internal class FieldDecoders(
    private val decoding: Decoding,
    private val owner: String,
    private val keys: KeySet,
    private val entries: List<Pair<PositionedValue, Positioned>>,
    private val at: Positioned,
    private val withoutElement: String? = null,
) {
    private val claimed = LinkedHashSet<String>()

    /** The lines the keys' owner takes up. */
    val range: SourceRange get() = SourceRange(at.at.file, at.at.line, at.endLine)

    /** Records a diagnostic about these keys, at [where]. */
    fun diagnostic(message: String, where: Positioned = at, code: String = FailureCodes.FLOW_INVALID) =
        decoding.diagnostic(message, where.at, code)

    /** A diagnostic for every key written here that no decoder claimed. */
    fun reportUnclaimed() {
        entries.filterNot { (key, _) -> key.written in claimed }.forEach { (key, _) ->
            val name = key.written
            val removed = keys.removed[name]
            when {
                removed != null -> diagnostic("`$name` $removed", key)
                name in keys.notBuilt -> diagnostic("`$name` is not built yet", key, Maestro3DiagnosticCodes.KEY_NOT_BUILT)
                withoutElement != null && keys.elementKeys == null && name in OF_AN_ELEMENT ->
                    diagnostic("$owner $withoutElement, so it has no `$name`", key)
                else -> diagnostic("$owner has no `$name`. It takes: ${keys.keys.joinToString(", ") { it.name }}", key)
            }
        }
    }

    /** Whether [key] is written here. */
    fun wrote(key: Key): Boolean = entries.any { (written, _) -> written.written == key.name }

    /** The value of [key]: a literal, one script, or text with scripts inside it. */
    fun text(key: TextKey): Expr<String>? {
        val node = take(key) ?: return null
        return expr(node, key.name, key.type, textAsWritten(node)) { TextTemplate(it, node.at) }
    }

    /** The value of [key]: a literal that fits its type, or one script. */
    fun <T> typed(key: ValueKey<T>): Expr<T>? {
        val node = take(key) ?: return null
        return expr(node, key.name, key.type, scriptValue(node), template = null)
    }

    /** [text], for a key the command cannot do without. */
    fun requiredText(key: TextKey): Expr<String>? = text(needed(key))

    /** [typed], for a key the command cannot do without. */
    fun <T> required(key: ValueKey<T>): Expr<T>? = typed(needed(key))

    /** A diagnostic when neither [one] nor [other] is written. */
    fun needsOneOf(one: Key, other: Key) {
        if (!wrote(one) && !wrote(other)) diagnostic("$owner needs `${one.name}` or `${other.name}`")
    }

    /** `optional` and `description`, which every command takes. */
    fun common(keys: EveryCommandKeys): CommonKeys = CommonKeys(typed(keys.optional) ?: Literal(false), text(keys.description))

    /**
     * What a command acts on: an element, by the keys of one, or a point.
     *
     * @param asPoint makes the point of what is written for [point].
     */
    fun <P> elementOrPoint(element: ElementKeys, point: ValueKey<P>, asPoint: (Expr<P>) -> Point): ElementOrPoint? {
        if (!wrote(point)) {
            claimed += point.name
            val missing = "$owner needs an element or a point"
            return element(element, Defaults.ELEMENT_TIMEOUT_MS, Defaults.ELEMENT_STABLE, missing)?.let {
                ElementOrPoint.OnElement(it)
            }
        }
        element.selector.all.forEach { key ->
            val why = "`${key.name}` says which element, and cannot be combined with `${point.name}`: $owner takes an element or a point"
            take(key)?.let { diagnostic(why, it) }
        }
        listOf(element.timeout, element.stable).forEach { key ->
            val given = take(key)
            if (given != null) diagnostic("a point has no `${key.name}`", given)
        }
        return typed(point)?.let { ElementOrPoint.AtPoint(asPoint(it)) }
    }

    /**
     * An element: which one, and how to wait for it.
     *
     * @param timeoutMs how long it is waited for when the flow does not say.
     * @param stable whether it has to stop moving when the flow does not say.
     * @param missing the diagnostic when none of the keys that say which element is written.
     */
    fun element(keys: ElementKeys, timeoutMs: Long, stable: Boolean, missing: String? = null): Element? {
        val selector = selector(keys.selector, missing)
        val timeout = typed(keys.timeout) ?: Literal(timeoutMs)
        val isStable = typed(keys.stable) ?: Literal(stable)
        return selector?.let { Element(it, timeout, isStable) }
    }

    private fun selector(keys: SelectorKeys, missing: String?): ElementSelector? {
        val selector = ElementSelector(
            text = text(keys.text),
            visibleText = text(keys.visibleText),
            accessibilityLabel = text(keys.accessibilityLabel),
            placeholder = text(keys.placeholder),
            id = text(keys.id),
        )
        if (keys.all.none(::wrote)) {
            diagnostic(missing ?: "$owner needs one of ${keys.all.joinToString(", ") { "`${it.name}`" }}")
            return null
        }
        return selector
    }

    /**
     * What has to hold, under [key], or null when the key is not written. An element in a condition is looked
     * for once unless the flow says how long to wait.
     */
    fun condition(key: ConditionKey): Condition? {
        val node = take(key) ?: return null
        val parts = key.inside
        if (node !is PositionedMap || node.entries.isEmpty()) {
            diagnostic("`${key.name}` needs one of ${parts.keys.joinToString(", ") { "`${it.name}`" }}", node)
            return null
        }
        val inside = FieldDecoders(decoding, "`${key.name}`", parts, node.entries, node)
        val condition = Condition(
            visible = inside.conditionElement(parts.visible),
            notVisible = inside.conditionElement(parts.notVisible),
            isTrue = inside.typed(parts.isTrue),
        )
        inside.reportUnclaimed()
        return condition
    }

    private fun conditionElement(key: ElementKey): Element? {
        val node = take(key) ?: return null
        val alone = key.inside
        val entries = keysWritten(node, alone)
        if (entries == null) {
            diagnostic(notItsKeys("`${key.name}`", node, alone), node)
            return null
        }
        val inside = FieldDecoders(decoding, "`${key.name}`", alone, entries, node)
        val element = inside.element(alone.element, Defaults.CONDITION_TIMEOUT_MS, Defaults.CONDITION_STABLE)
        inside.reportUnclaimed()
        return element
    }

    /**
     * What a `runFlow` executes: the flow file under [file], or the commands under [commands]. The file's path
     * is kept as written. Nothing here resolves it, checks it or reads it: until the loader links the flow, the
     * reference's path is the file it is written in.
     */
    fun flowToRun(file: PathKey, commands: CommandsKey): FlowToRun? {
        val inFile = path(file)
        val inline = commands(commands)
        return when {
            wrote(file) && wrote(commands) -> {
                diagnostic("$owner takes a file or `${commands.name}`, not both")
                null
            }
            wrote(file) -> inFile?.let { FlowToRun.InFile(SubflowRef(decoding.file, it)) }
            wrote(commands) -> inline?.let { FlowToRun.Inline(it) }
            else -> {
                diagnostic("$owner needs a file or `${commands.name}`")
                null
            }
        }
    }

    /**
     * The script file under [key]. Its path is kept as written. Nothing here resolves it, checks it or reads
     * it: until the loader links the flow, the script is the file it is written in, with no text.
     */
    fun scriptFile(key: PathKey): ScriptFile? =
        path(needed(key))?.let { ScriptFile(decoding.file, it, source = "", mentioningFile = decoding.mentioningFile) }

    /** The path under [key], as written. A path is never a script. */
    private fun path(key: PathKey): String? {
        val node = take(key) ?: return null
        val written = literal(node, key.name, TextType, textAsWritten(node)) ?: return null
        if (partsOf(written).any { it is Part.Code }) {
            diagnostic("a file path is read when the flow loads, so `${key.name}` cannot be a script", node)
            return null
        }
        return written
    }

    /** The variables under [key], each a name and text. */
    fun variables(key: VariablesKey): Map<String, Expr<String>> {
        val node = take(key) ?: return emptyMap()
        if (node !is PositionedMap) {
            diagnostic("`${key.name}` takes a map of names to values", node)
            return emptyMap()
        }
        return node.entries.mapNotNull { (name, entry) ->
            expr(entry, name.written, TextType, textAsWritten(entry)) { TextTemplate(it, entry.at) }?.let { name.written to it }
        }.toMap()
    }

    /**
     * The commands under [key], or null when the key is not written.
     *
     * @param mayBeEmpty whether a list with no command in it is taken. Where it is not, it is a diagnostic.
     */
    fun commands(key: CommandsKey, mayBeEmpty: Boolean = true): List<FlowCommand>? {
        val node = take(key) ?: return null
        if (node !is PositionedList) {
            diagnostic("`${key.name}` takes a list of commands", node)
            return null
        }
        if (!mayBeEmpty && node.items.isEmpty()) diagnostic("$owner needs at least one command in `${key.name}`", node)
        return decoding.commands(node)
    }

    /**
     * [commands], for a key the command cannot do without. The list has to hold a command: the commands that
     * need it loop over it, and a loop over nothing has no step that could end it.
     */
    fun requiredCommands(key: CommandsKey): List<FlowCommand>? = commands(needed(key), mayBeEmpty = false)

    /** The text under [key], kept as written: a script in it is not a script. */
    fun written(key: WrittenKey): String? = take(key)?.let { literal(it, key.name, TextType, textAsWritten(it)) }

    /** The texts in the list under [key], each kept as written. */
    fun writtenList(key: WrittenListKey): List<String> {
        val node = take(key) ?: return emptyList()
        if (node !is PositionedList) {
            diagnostic("`${key.name}` takes a list", node)
            return emptyList()
        }
        return node.items.mapNotNull { literal(it, key.name, TextType, textAsWritten(it)) }
    }

    /** [key], with a diagnostic when it is not written. */
    private fun <K : Key> needed(key: K): K {
        if (!wrote(key)) diagnostic("$owner needs `${key.name}`")
        return key
    }

    /**
     * What is written for [key], which this claims. A key that is not declared for this place is refused: it is
     * a mistake in a decoder, not in a flow.
     */
    private fun take(key: Key): Positioned? {
        val declared = keys.keys.any { it === key }
        require(declared) { "`${key.name}` is not a key declared for $owner, so its decoder cannot read it" }
        claimed += key.name
        return entries.firstOrNull { (written, _) -> written.written == key.name }?.second
    }

    /**
     * The value at [node]: a literal, one script, or, where [template] is given, text with scripts inside it.
     *
     * @param given what is written at [node], for when nothing in it is a script.
     */
    private fun <T> expr(node: Positioned, name: String, type: ValueType<T>, given: ScriptValue, template: ((List<Part>) -> Expr<T>)?): Expr<T>? {
        val written = (node as? PositionedValue)?.scalar as? ScriptValue.Text
        val parts = written?.let { (text) -> partsOf(text) }.orEmpty()
        val scripts = parts.filterIsInstance<Part.Code>()
        scripts.forEach { (script) ->
            decoding.scriptSyntax.syntaxError(script)?.let {
                diagnostic("`\${$script}` is not JavaScript that can be read: $it", node)
            }
        }
        return when {
            scripts.isEmpty() -> literal(node, name, type, given)?.let { Literal(it) }
            parts.size == 1 -> scripts.single().let { (script) -> Script(script, type, node.at) }
            template != null -> template(parts)
            else -> {
                val write = multiplied(parts)?.let { ": write `$it`" }.orEmpty()
                diagnostic("`$name` takes ${type.takes}, so a script has to be the whole value$write", node)
                null
            }
        }
    }

    /** [given], which is what is written at [node], as a [type], with nothing in it read as a script. */
    private fun <T> literal(node: Positioned, name: String, type: ValueType<T>, given: ScriptValue): T? =
        when (val parsed = type.from(given)) {
            is Parsed.Ok -> parsed.let { (fits) -> fits }
            is Parsed.Bad -> {
                val why = if (type === PointType && node is PositionedValue) Parsed.Bad(POINT_AS_TEXT) else parsed
                diagnostic(valueInvalidMessage(name, type, null, given, why), node, Maestro3FailureCodes.VALUE_INVALID)
                null
            }
        }

    private companion object {
        const val POINT_AS_TEXT = "write a list of two percentages, [\"50%\", \"50%\"]"

        /** Every key that is only ever a key of an element, built or not. */
        val OF_AN_ELEMENT: Set<String> = ElementAlone.keys.map {
            it.name
        }.toSet() + ElementAlone.notBuilt + ElementAlone.removed.keys
    }
}

/**
 * The keys [node] stands for at a place that takes [keys], with the shorthand written out: a map is its own
 * keys, a bare value is the main argument, and a bare list is the place's list argument. Null when the place
 * has no such shorthand.
 */
internal fun keysWritten(node: Positioned, keys: KeySet): List<Pair<PositionedValue, Positioned>>? {
    val standsFor = when (node) {
        is PositionedMap -> return node.entries
        is PositionedValue -> keys.mainArgument
        is PositionedList -> keys.listArgument
    }
    return standsFor?.let { listOf(PositionedValue(ScriptValue.Text(it.name), it.name, node.at, node.at.line) to node) }
}

/** What to say of [owner] when [node] is a shorthand the place does not have. */
internal fun notItsKeys(owner: String, node: Positioned, keys: KeySet): String {
    val main = keys.mainArgument
    return if (node is PositionedList && main != null) {
        "$owner takes its `${main.name}` or its keys, not a list"
    } else {
        "$owner has no shorthand: write its keys"
    }
}

/**
 * What is written at [node], for a key that takes text. A number or a boolean is the text the flow writes, so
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

/**
 * [text] as the text and the scripts in it, in the order written. A `${` that is never closed is text. It is a
 * loop and not a function that calls itself, because a value can hold any number of scripts.
 */
private fun partsOf(text: String): List<Part> {
    val parts = mutableListOf<Part>()
    var read = 0
    while (read < text.length) {
        val open = text.indexOf("\${", read)
        val close = if (open < 0) -1 else closingBrace(text, from = open + 2)
        if (close < 0) break
        if (open > read) parts += Part.Text(text.substring(read, open))
        parts += Part.Code(text.substring(open + 2, close))
        read = close + 1
    }
    if (read < text.length) parts += Part.Text(text.substring(read))
    return parts
}

/**
 * Where the brace that closes a script is, or -1 when nothing closes it. The braces the script itself opens
 * are counted. A brace inside a JavaScript string is not one: a string in single quotes, in double quotes or in
 * backticks is read to the quote that ends it, and a backslash takes the character after it. A `${` inside a
 * template literal opens code of its own, which ends at its own brace.
 *
 * Nothing else of JavaScript is read, so a brace in a comment or in a regular expression still counts.
 */
private fun closingBrace(text: String, from: Int): Int {
    // What is open, innermost last: a brace, or the quote a string started with.
    val open = ArrayDeque<Char>()
    var index = from
    while (index < text.length) {
        val char = text[index]
        val quote = open.lastOrNull()?.takeIf { it in QUOTES }
        when {
            quote != null && char == '\\' -> index++
            quote != null && char == quote -> open.removeLast()
            quote == '`' && text.startsWith("\${", index) -> {
                open.addLast('{')
                index++
            }
            quote != null -> Unit
            char in QUOTES || char == '{' -> open.addLast(char)
            char == '}' -> if (open.isEmpty()) return index else open.removeLast()
        }
        index++
    }
    return -1
}

/** What starts and ends a JavaScript string. A backtick is a template literal. */
private const val QUOTES = "'\"`"

/** `${S}000` as `${S * 1000}`: one script with only zeros after it, which 2.x joined up and read as a number. */
private fun multiplied(parts: List<Part>): String? {
    val script = parts.firstOrNull() as? Part.Code
    val zeros = (parts.lastOrNull() as? Part.Text)?.text.orEmpty()
    val joinedUp = parts.size == 2 && zeros.isNotEmpty() && zeros.all { it == '0' }
    return script.takeIf { joinedUp }?.let { (code) -> "\${$code * 1$zeros}" }
}
