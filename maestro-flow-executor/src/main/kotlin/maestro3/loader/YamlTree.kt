package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.SourceLocation
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.exceptions.Mark
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.MappingNode
import org.snakeyaml.engine.v2.nodes.Node
import org.snakeyaml.engine.v2.nodes.ScalarNode
import org.snakeyaml.engine.v2.nodes.SequenceNode
import org.snakeyaml.engine.v2.nodes.Tag
import java.nio.file.Path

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
 * @param file the file the text is from, for the position of each node.
 */
internal fun parseYaml(text: String, file: Path): YamlParse =
    try {
        val documents = Compose(LoadSettings.builder().build()).composeAllFromString(text).toList()
        val unreadable = documents.firstNotNullOfOrNull(::unreadable)
        if (unreadable == null) {
            YamlParse.Documents(documents.map { positioned(it, file) })
        } else {
            YamlParse.Problem(problem(unreadable.why, unreadable.node.startMark.orElse(null), file))
        }
    } catch (malformed: YamlEngineException) {
        val marked = malformed as? MarkedYamlEngineException
        val why = marked?.problem ?: malformed.message
        YamlParse.Problem(problem("the YAML does not parse: $why", marked?.problemMark?.orElse(null), file))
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
