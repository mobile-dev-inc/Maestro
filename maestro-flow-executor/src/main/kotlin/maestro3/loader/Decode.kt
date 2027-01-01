package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowHeader
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptSyntax
import maestro.flowexecutor.maestro3.commands.SourceLocation
import java.nio.file.Path

/**
 * What came of decoding one flow file.
 *
 * @property flow the flow, or null when the file has a problem.
 * @property diagnostics every problem found in the file.
 */
internal class Decoded(val flow: Flow?, val diagnostics: List<Diagnostic>)

/**
 * Decodes the text of one flow file into a flow. It reads no file and executes nothing. It does not stop at the
 * first problem: a command with a problem is left out and the ones beside it are still decoded.
 *
 * @param file the file the text is from. A path the flow writes is resolved from it, and not checked or read.
 * @param scriptSyntax checks each `${...}`.
 * @param mentioning makes the value a path is later resolved from, for the flow file and each script file.
 */
internal fun decode(text: String, file: Path, scriptSyntax: ScriptSyntax, mentioning: (Path) -> MentioningFile): Decoded =
    when (val parsed = parseYaml(text, file)) {
        is YamlParse.Problem -> Decoded(null, listOf(parsed.problem))
        is YamlParse.Documents -> Decoding(file, scriptSyntax, mentioning).flow(parsed.documents)
    }

/** One decode of one file: it collects the problems as it goes. */
internal class Decoding(val file: Path, val scriptSyntax: ScriptSyntax, val mentioning: (Path) -> MentioningFile) {
    private val problems = mutableListOf<Diagnostic>()

    /** How many problems have been found so far. */
    val problemCount: Int get() = problems.size

    /** Records a problem at [at]. */
    fun problem(message: String, at: SourceLocation, code: String = FailureCodes.FLOW_INVALID) {
        problems += Diagnostic(code, message, at.file, at.line, at.column)
    }

    /** The flow in [documents]: a header and a list of commands, or a list of commands alone. */
    fun flow(documents: List<Positioned>): Decoded {
        val first = documents.firstOrNull()
        val second = documents.getOrNull(1)
        val flow = when {
            documents.size == 1 && first is PositionedList -> flow(header = null, commands = first)
            documents.size == 2 && first is PositionedMap && second is PositionedList -> flow(first, second)
            else -> {
                problem(FLOW_SHAPE, first?.at ?: SourceLocation(file, 1, null))
                null
            }
        }
        return Decoded(flow.takeIf { problems.isEmpty() }, problems.toList())
    }

    @Suppress("UnusedParameter") // The header is decoded with the keys, in the next commit.
    private fun flow(header: PositionedMap?, commands: PositionedList): Flow = Flow(
        header = FlowHeader(null, null, emptyList(), emptyMap(), emptyList(), emptyList(), file),
        commands = commands(commands),
        files = emptyList(),
        mentioningFile = mentioning(file),
    )

    /** The commands in [list]. One that has a problem is left out. */
    fun commands(list: PositionedList): List<FlowCommand> = list.items.mapNotNull(::command)

    private fun command(item: Positioned): FlowCommand? {
        val name = when (item) {
            is PositionedValue -> item
            is PositionedMap -> item.entries.singleOrNull()?.first
            is PositionedList -> null
        }
        if (name == null) {
            problem("a command is its name, or its name and then its keys", item.at)
            return null
        }
        val written = name.written
        val removed = CommandSpecs.removedCommands[written]
        when {
            removed != null -> problem("`$written` is removed: $removed", item.at)
            written in CommandSpecs.notBuilt -> problem("`$written` is not built yet", item.at, Maestro3DiagnosticCodes.COMMAND_NOT_BUILT)
            else -> problem("there is no command `$written`", item.at, Maestro3DiagnosticCodes.COMMAND_UNKNOWN)
        }
        return null
    }

    private companion object {
        const val FLOW_SHAPE = "a flow is a header, a line of `---` and a list of commands, or a list of commands alone"
    }
}
