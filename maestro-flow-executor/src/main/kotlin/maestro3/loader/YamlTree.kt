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
    class Problem(val problem: Diagnostic) : YamlParse
}

/**
 * Reads [text] as YAML 1.2. It is the only code that knows the YAML library.
 *
 * A file is held to two limits before anything walks it, so that text which is cheap to write cannot cost
 * the memory or the stack of whoever reads it: how deep it nests, and how many values it stands for once every
 * alias is written out.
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
            YamlParse.Problem(problem(TOO_DEEP, tooDeep.startMark.orElse(null), file))
        }
    } catch (malformed: YamlEngineException) {
        val marked = malformed as? MarkedYamlEngineException
        val why = marked?.problem ?: malformed.message
        YamlParse.Problem(problem("the YAML does not parse: $why", marked?.problemMark?.orElse(null), file))
    }

private fun composed(documents: List<Node>, file: Path): YamlParse {
    val sizes = documents.map(::sizeOf)
    val unreadable = documents.firstNotNullOfOrNull(::unreadable)
    val first = documents.firstOrNull()?.startMark?.orElse(null)
    return when {
        sizes.any { it.depth > MOST_NESTING } -> YamlParse.Problem(problem(TOO_DEEP, first, file))
        sizes.sumOf { it.values } > MOST_VALUES -> YamlParse.Problem(problem(TOO_LARGE, first, file))
        unreadable != null -> YamlParse.Problem(problem(unreadable.why, unreadable.node.startMark.orElse(null), file))
        else -> YamlParse.Documents(documents.map { positioned(it, file) })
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
 * @property depth how deep it nests.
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
                sizes[node] = Size(values, 1 + (measured.maxOfOrNull { it.depth } ?: 0))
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
 * The first node in [node] that a flow cannot be read from: an anchor that contains itself, a key written twice in
 * one map, or a key that is not one value.
 */
private fun unreadable(node: Node): Unreadable? = when {
    node.isRecursive -> Unreadable(node, "an anchor cannot contain itself")
    node is MappingNode -> writtenTwice(node) ?: node.value.firstNotNullOfOrNull { entry ->
        if (entry.keyNode is ScalarNode) unreadable(entry.valueNode) else Unreadable(entry.keyNode, "a key has to be one value")
    }
    node is SequenceNode -> node.value.firstNotNullOfOrNull(::unreadable)
    else -> null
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

private fun value(node: ScalarNode, file: Path): PositionedValue =
    PositionedValue(scalar(node), node.value, location(node.startMark.orElse(null), file), endLine(node))

/**
 * The value of [node], by the type the library gave it. With its default settings that is YAML 1.2's JSON
 * schema: `true`, `false`, `null`, an empty value and a JSON number are typed, and everything else is text.
 */
private fun scalar(node: ScalarNode): ScriptValue = when (node.tag) {
    Tag.NULL -> ScriptValue.Null
    Tag.BOOL -> ScriptValue.Bool(node.value.toBoolean())
    Tag.INT, Tag.FLOAT -> node.value.toDoubleOrNull()?.let { ScriptValue.Number(it) } ?: ScriptValue.Text(node.value)
    else -> ScriptValue.Text(node.value)
}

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

private fun problem(message: String, mark: Mark?, file: Path): Diagnostic =
    Diagnostic(FailureCodes.FLOW_INVALID, message, file, mark.line(), mark.column())

/** The line of [this], counted from 1. A position the library did not give is the first line. */
private fun Mark?.line(): Int = if (this == null) 1 else line + 1

/** The column of [this], counted from 1, or null for a position the library did not give. */
private fun Mark?.column(): Int? = this?.let { it.column + 1 }

/** How many lists and maps deep a flow file may go: about 25 commands inside each other. */
private const val MOST_NESTING = 100

/** How many values, lists and maps a flow file may stand for once every alias is written out. */
private const val MOST_VALUES = 200_000L

private const val TOO_DEEP = "the YAML is nested too deep: a flow file goes at most $MOST_NESTING lists and maps deep"
private const val TOO_LARGE =
    "the YAML is too large: with every alias written out it stands for more than $MOST_VALUES values"
