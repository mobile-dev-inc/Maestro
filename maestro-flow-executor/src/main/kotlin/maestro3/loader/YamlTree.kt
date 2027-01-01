package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.SourceLocation
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.api.lowlevel.Parse
import org.snakeyaml.engine.v2.events.Event
import org.snakeyaml.engine.v2.exceptions.Mark
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * A node of a YAML document, with where it is written.
 *
 * @property at where the node starts.
 * @property endLine the last line the node takes up, counted from 1.
 */
internal sealed interface Positioned {
    val at: SourceLocation
    val endLine: Int
}

/**
 * One value, typed as YAML 1.2 types it: `yes` is text, and only `true` and `false` are booleans.
 *
 * @property scalar the value.
 * @property written the value's text as the file has it, which is what a key is known by: YAML reads the key
 * `true` as a boolean.
 */
internal class PositionedValue(
    val scalar: ScriptValue,
    val written: String,
    override val at: SourceLocation,
    override val endLine: Int,
) : Positioned

/** A YAML list. */
internal class PositionedList(val items: List<Positioned>, override val at: SourceLocation, override val endLine: Int) : Positioned

/** A YAML map, with its entries in the order written. */
internal class PositionedMap(
    val entries: List<Pair<PositionedValue, Positioned>>,
    override val at: SourceLocation,
    override val endLine: Int,
) : Positioned

/** What came of reading a file as YAML. */
internal sealed interface YamlParse {
    /** The documents of the file, in the order written. */
    class Documents(val documents: List<Positioned>) : YamlParse

    /** The file is not YAML a flow can be read from. */
    class Unreadable(val diagnostic: Diagnostic) : YamlParse
}

/**
 * Reads [text] as YAML 1.2. It is the only code that knows the YAML library.
 *
 * A file is held to three limits before anything walks it, so that text which is cheap to write cannot cost
 * the time, the memory or the stack of whoever reads it: how many documents it has, how deep it nests, and how
 * many values it stands for once every alias is written out.
 *
 * @param file the file the text is from, for the position of each node.
 */
internal fun parseYaml(text: String, file: Path): YamlParse =
    try {
        val settings = LoadSettings.builder().build()
        val tooDeep = Parse(settings).parseString(text).firstOrNull(Nesting()::isTooDeepAt)
        if (tooDeep == null) {
            composed(Compose(settings).composeAllFromString(text).toList(), file)
        } else {
            YamlParse.Unreadable(diagnostic(TOO_DEEP, tooDeep.startMark.orElse(null), file))
        }
    } catch (malformed: YamlEngineException) {
        val marked = malformed as? MarkedYamlEngineException
        val why = marked?.problem ?: malformed.message
        YamlParse.Unreadable(diagnostic("the YAML does not parse: $why", marked?.problemMark?.orElse(null), file))
    }

/**
 * The limits are looked at in the order of what they cost: how many documents, then the size of each, which
 * is found without following an alias twice. Only a file inside all three is walked for what a flow cannot be
 * read from, because that walk follows every alias each time it is used.
 */
private fun composed(documents: List<Node>, file: Path): YamlParse {
    val first = documents.firstOrNull()?.startMark?.orElse(null)
    if (documents.size > MOST_DOCUMENTS) {
        return YamlParse.Unreadable(diagnostic("$TOO_MANY_DOCUMENTS: this one has ${documents.size}", first, file))
    }
    val sizes = documents.map(::sizeOf)
    return when {
        sizes.any { it.depth > MOST_NESTING } -> YamlParse.Unreadable(diagnostic(TOO_DEEP, first, file))
        sizes.sumOf { it.values } > MOST_VALUES -> YamlParse.Unreadable(diagnostic(TOO_LARGE, first, file))
        else -> documents.firstNotNullOfOrNull(::unreadable)?.let {
            YamlParse.Unreadable(diagnostic(it.why, it.node.startMark.orElse(null), file))
        } ?: YamlParse.Documents(documents.map { positioned(it, file) })
    }
}

/** How deep the lists and maps of a file are open, counted as the file is read and before anything is built. */
private class Nesting {
    private var open = 0

    /** Whether [event] opens a list or a map deeper than a flow can go. */
    fun isTooDeepAt(event: Event): Boolean {
        when (event.eventId) {
            Event.ID.SequenceStart, Event.ID.MappingStart -> open++
            Event.ID.SequenceEnd, Event.ID.MappingEnd -> open--
            else -> Unit
        }
        return open > MOST_NESTING
    }
}

/**
 * How much a node stands for once every alias in it is written out.
 *
 * @property values how many values, lists and maps, counted up to one past the limit.
 * @property depth how many lists and maps deep it nests. One value is not a level.
 */
private class Size(val values: Long, val depth: Int)

/**
 * The size of [root] with its aliases written out, found without writing them out: a node that is used many
 * times is measured once. It is a loop and not a function that calls itself, because aliases can make a tree
 * deeper than the text is. An anchor inside itself counts as nothing here. It is reported as its own problem.
 */
private fun sizeOf(root: Node): Size {
    val sizes = IdentityHashMap<Node, Size>()
    val open = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    val toMeasure = ArrayDeque(listOf(root))
    while (toMeasure.isNotEmpty()) {
        val node = toMeasure.last()
        val inside = inside(node)
        val notMeasured = inside.filter { it !in sizes && it !in open }
        when {
            node in sizes -> toMeasure.removeLast()
            notMeasured.isEmpty() -> {
                val measured = inside.mapNotNull { sizes[it] }
                val values = (1 + measured.sumOf { it.values }).coerceAtMost(MOST_VALUES + 1)
                val level = if (node is ScalarNode) 0 else 1
                sizes[node] = Size(values, level + (measured.maxOfOrNull { it.depth } ?: 0))
                open.remove(node)
                toMeasure.removeLast()
            }
            else -> {
                open.add(node)
                toMeasure.addAll(notMeasured)
            }
        }
    }
    return sizes.getValue(root)
}

private fun inside(node: Node): List<Node> = when (node) {
    is MappingNode -> node.value.flatMap { listOf(it.keyNode, it.valueNode) }
    is SequenceNode -> node.value
    else -> emptyList()
}

/** A node a flow cannot be read from, and why. */
private class Unreadable(val node: Node, val why: String)

/**
 * The first node in [node] that a flow cannot be read from: an anchor that contains itself, a tag that cannot be
 * honoured, a key written twice in one map, or a key that is not one value.
 */
private fun unreadable(node: Node): Unreadable? = when {
    node.isRecursive -> Unreadable(node, "an anchor cannot contain itself")
    !honoured(node) -> Unreadable(node, notHonoured(node))
    node is MappingNode -> writtenTwice(node) ?: node.value.firstNotNullOfOrNull { entry ->
        if (entry.keyNode is ScalarNode) unreadable(entry.keyNode) ?: unreadable(entry.valueNode) else Unreadable(entry.keyNode, "a key has to be one value")
    }
    node is SequenceNode -> node.value.firstNotNullOfOrNull(::unreadable)
    else -> null
}

/** Whether [node]'s tag is one a flow is read from, and for one value, whether the value is what the tag says. */
private fun honoured(node: Node): Boolean = when (node) {
    is ScalarNode -> scalar(node) != null
    is SequenceNode -> node.tag == Tag.SEQ
    is MappingNode -> node.tag == Tag.MAP
    else -> false
}

private fun notHonoured(node: Node): String {
    val tag = node.tag.value.replace(YAML_TAGS, "!!")
    return if (node is ScalarNode && node.tag in VALUE_TAGS) {
        "`${node.value}` is not what its tag `$tag` says it is"
    } else {
        "a flow cannot use the tag `$tag`"
    }
}

/** The second of two keys of [map] that are written the same, or null when every key is written once. */
private fun writtenTwice(map: MappingNode): Unreadable? {
    val seen = HashSet<String>()
    val again = map.value.map { it.keyNode }.filterIsInstance<ScalarNode>().firstOrNull { !seen.add(it.value) }
    return again?.let { Unreadable(it, "the key `${it.value}` is written twice in one map") }
}

private fun positioned(node: Node, file: Path): Positioned {
    val at = location(node.startMark.orElse(null), file)
    return when (node) {
        is ScalarNode -> value(node, file)
        is SequenceNode -> {
            val items = node.value.map { positioned(it, file) }
            PositionedList(items, at, items.maxOfOrNull { it.endLine } ?: endLine(node))
        }
        is MappingNode -> {
            val entries = node.value.map { value(it.keyNode as ScalarNode, file) to positioned(it.valueNode, file) }
            PositionedMap(entries, at, entries.maxOfOrNull { (_, entry) -> entry.endLine } ?: endLine(node))
        }
        else -> error("a YAML node that is not a value, a list or a map: ${node.nodeType}")
    }
}

private fun value(node: ScalarNode, file: Path): PositionedValue {
    val scalar = scalar(node) ?: error("a YAML value whose tag cannot be honoured: ${node.tag}")
    return PositionedValue(scalar, node.value, location(node.startMark.orElse(null), file), endLine(node))
}

/**
 * The value of [node], by its tag. With the library's default settings a value with no tag written gets one
 * by YAML 1.2's JSON schema: `true`, `false`, `null`, an empty value and a JSON number are typed, and
 * everything else is text. A tag the flow writes itself is honoured when the value is what the tag says, by the
 * same schema: `!!float 1d` is a number to Java and not to YAML.
 *
 * The library gives a value written `${NAME}`, with no quotes, a tag of its own. Nothing here acts on it: the
 * value is text, and a script like any other.
 *
 * Null for a tag that is not one of these, and for a value that is not what its tag says, such as
 * `!!bool yes`. The one exception is `.inf`, `-.inf` and `.nan`: the library types them as numbers with no tag
 * written, and here they are text.
 */
private fun scalar(node: ScalarNode): ScriptValue? = when (node.tag) {
    Tag.STR, Tag.ENV_TAG -> ScriptValue.Text(node.value)
    Tag.NULL -> ScriptValue.Null.takeIf { node.value in NULLS }
    Tag.BOOL -> BOOLEANS[node.value]?.let { ScriptValue.Bool(it) }
    Tag.INT -> number(node.value, YAML_INT)
    Tag.FLOAT -> number(node.value, YAML_FLOAT) ?: ScriptValue.Text(node.value).takeIf { node.value in NOT_FINITE }
    else -> null
}

/** [written] as a number, when it is one by [grammar]. Java reads more as a number than YAML writes as one. */
private fun number(written: String, grammar: Regex): ScriptValue.Number? =
    written.takeIf { grammar.matches(it) }?.toDoubleOrNull()?.let { ScriptValue.Number(it) }

/**
 * The last line [node] itself is written on. The library puts the end of a block of text, and of a map or a
 * list with nothing after it on its line, at the start of the line that follows.
 */
private fun endLine(node: Node): Int {
    val start = node.startMark.orElse(null)
    val end = node.endMark.orElse(null) ?: return start.line()
    return if (end.column == 0 && end.line + 1 > start.line()) end.line else end.line + 1
}

private fun location(mark: Mark?, file: Path): SourceLocation = SourceLocation(file, mark.line(), mark.column())

private fun diagnostic(message: String, mark: Mark?, file: Path): Diagnostic =
    Diagnostic(FailureCodes.FLOW_INVALID, message, file, mark.line(), mark.column())

/** The line of [this], counted from 1. A position the library did not give is the first line. */
private fun Mark?.line(): Int = if (this == null) 1 else line + 1

/** The column of [this], counted from 1, or null for a position the library did not give. */
private fun Mark?.column(): Int? = this?.let { it.column + 1 }

/** How many lists and maps deep a flow file may go: about 32 commands inside each other, at three levels each. */
private const val MOST_NESTING = 100

/** How many documents a flow file may have: a header and the commands. */
private const val MOST_DOCUMENTS = 2

/** How many values, lists and maps a flow file may stand for once every alias is written out. */
private const val MOST_VALUES = 200_000L

private const val TOO_DEEP = "the YAML is nested too deep: a flow file goes at most $MOST_NESTING lists and maps deep"
private const val TOO_MANY_DOCUMENTS = "a flow file is a header and a list of commands, or the list alone, so it has at most $MOST_DOCUMENTS documents"
private const val TOO_LARGE =
    "the YAML is too large: with every alias written out it stands for more than $MOST_VALUES values"

/** The tags one value can have. */
private val VALUE_TAGS = setOf(Tag.STR, Tag.ENV_TAG, Tag.NULL, Tag.BOOL, Tag.INT, Tag.FLOAT)
private val NULLS = setOf("", "null", "~")
private val BOOLEANS = mapOf("true" to true, "false" to false)

/** A whole number and a number, as YAML 1.2's JSON schema writes them. The library types an untagged value by the same two. */
private val YAML_INT = Regex("""-?(0|[1-9][0-9]*)""")
private val YAML_FLOAT = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]*)?([eE][-+]?[0-9]+)?""")

/** What YAML 1.2 writes for a number that is not finite. */
private val NOT_FINITE = setOf(".inf", "-.inf", ".nan")

/** What a tag written `!!name` is in full. */
private const val YAML_TAGS = "tag:yaml.org,2002:"
