package maestro.flowexecutor.maestro3.loader

import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes
import maestro.flowexecutor.maestro3.commands.Flow
import maestro.flowexecutor.maestro3.commands.FlowCommand
import maestro.flowexecutor.maestro3.commands.FlowHeader
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes
import maestro.flowexecutor.maestro3.commands.MentioningFile
import maestro.flowexecutor.maestro3.commands.ScriptSyntax
import maestro.flowexecutor.maestro3.commands.ScriptValue
import maestro.flowexecutor.maestro3.commands.SourceLocation
import java.nio.file.Path

/**
 * What came of decoding one flow file.
 *
 * @property flow the flow, with each command that has a problem of its own left out, so that the files the others
 * name can still be looked for. Null when the file is not a flow at all. It is a flow to execute only when
 * [diagnostics] is empty.
 * @property diagnostics every problem found in the file.
 */
internal class Decoded(val flow: Flow?, val diagnostics: List<Diagnostic>)

/**
 * Decodes the text of one flow file into a flow. It reads no file and executes nothing. It does not stop at the
 * first problem: a command with a diagnostic is left out and the ones beside it are still decoded.
 *
 * @param file the file the text is from, which is where each problem and each command is said to be. A path
 * the flow writes is kept as written: nothing here joins it to this one.
 * @param scriptSyntax checks each `${...}`.
 * @param mentioningFile the flow file, as what a path written in it is resolved from.
 * @param needsAppId whether the flow has to name the app it tests: a saved top-level flow does.
 */
internal fun decode(
    text: String,
    file: Path,
    scriptSyntax: ScriptSyntax,
    mentioningFile: MentioningFile,
    needsAppId: Boolean,
): Decoded =
    when (val parsed = parseYaml(text, file)) {
        is YamlParse.Unreadable -> Decoded(null, listOf(parsed.diagnostic))
        is YamlParse.Documents -> Decoding(file, scriptSyntax, mentioningFile).flow(parsed.documents, needsAppId)
    }

/** One decode of one file: it collects the diagnostics as it goes. */
internal class Decoding(val file: Path, val scriptSyntax: ScriptSyntax, val mentioningFile: MentioningFile) {
    private val diagnostics = mutableListOf<Diagnostic>()

    /** How many of [diagnostics] are of a command inside another, and so not the outer command's own. */
    private var ofCommandsInside = 0

    /** Records a diagnostic at [at]. */
    fun diagnostic(message: String, at: SourceLocation, code: String = FailureCodes.FLOW_INVALID) {
        diagnostics += Diagnostic(code, message, at.file, at.line, at.column)
    }

    /** The flow in [documents]: a header and a list of commands, or a list of commands alone. */
    fun flow(documents: List<Positioned>, needsAppId: Boolean): Decoded {
        val first = documents.firstOrNull()
        val second = documents.getOrNull(1)
        val flow = when {
            documents.size == 1 && first is PositionedList -> flow(header = null, commands = first, needsAppId)
            documents.size == 2 && first is PositionedMap && second is PositionedList -> flow(first, second, needsAppId)
            else -> {
                diagnostic(FLOW_SHAPE, first?.at ?: SourceLocation(file, 1, null))
                null
            }
        }
        return Decoded(flow, diagnostics.toList())
    }

    private fun flow(header: PositionedMap?, commands: PositionedList, needsAppId: Boolean): Flow {
        val keys = FieldDecoders(this, "the header", HeaderKeys, header?.entries.orEmpty(), header ?: commands)
        val decoded = FlowHeader(
            appId = keys.text(HeaderKeys.appId),
            name = keys.written(HeaderKeys.name),
            tags = keys.writtenList(HeaderKeys.tags),
            env = keys.variables(HeaderKeys.env),
            onFlowStart = keys.commands(HeaderKeys.onFlowStart).orEmpty(),
            onFlowComplete = keys.commands(HeaderKeys.onFlowComplete).orEmpty(),
            file = file,
        )
        keys.reportUnclaimed()
        if (needsAppId && !keys.wrote(HeaderKeys.appId)) {
            diagnostic(NO_APP_ID, SourceLocation(file, 1, null), Maestro3FailureCodes.APP_ID_MISSING)
        }
        return Flow(decoded, commands(commands), files = emptyList(), mentioningFile = mentioningFile)
    }

    /**
     * The commands in [list]. One that has a diagnostic of its own is left out. A command that holds a list of
     * commands is not left out for theirs: it keeps the ones that did decode, so the files they name are still
     * looked for.
     */
    fun commands(list: PositionedList): List<FlowCommand> {
        val before = diagnostics.size
        val commands = list.items.mapNotNull(::command)
        ofCommandsInside += diagnostics.size - before
        return commands
    }

    private fun command(item: Positioned): FlowCommand? {
        val written = when (item) {
            is PositionedValue -> item to null
            is PositionedMap -> item.entries.singleOrNull()
            is PositionedList -> null
        }
        if (written == null) {
            diagnostic("a command is its name, or its name and then its keys", item.at)
            return null
        }
        val (key, keys) = written
        val name = key.written
        val spec = CommandSpecs.all.firstOrNull { it.name == name }
        val removed = CommandSpecs.removedCommands[name]
        when {
            spec != null -> return command(spec, item, keys)
            removed != null -> diagnostic("`$name` is removed: $removed", item.at)
            name in CommandSpecs.notBuilt || name in CommandSpecs.unchangedNotBuilt ->
                diagnostic("`$name` is not built yet", item.at, Maestro3DiagnosticCodes.COMMAND_NOT_BUILT)
            else -> diagnostic("there is no command `$name`", item.at, Maestro3DiagnosticCodes.COMMAND_UNKNOWN)
        }
        return null
    }

    /**
     * The command [spec] declares, from what is written for it.
     *
     * @param item the whole command.
     * @param written what follows the command's name, or null when nothing does. A name with a colon and no value
     * after it, `- launchApp:`, is the name alone.
     */
    private fun command(spec: CommandSpec, item: Positioned, written: Positioned?): FlowCommand? {
        val owner = "`${spec.name}`"
        val given = written?.takeUnless { it is PositionedValue && it.scalar == ScriptValue.Null }
        val entries = if (given == null) emptyList() else keysWritten(given, spec)
        if (given != null && entries == null) {
            diagnostic(notItsKeys(owner, given, spec), item.at)
            return null
        }
        val before = diagnostics.size
        val insideBefore = ofCommandsInside
        val keys = FieldDecoders(this, owner, spec, entries.orEmpty(), item, spec.withoutElement)
        val command = spec.build(keys)
        keys.reportUnclaimed()
        val own = diagnostics.size - before - (ofCommandsInside - insideBefore)
        return command.takeIf { own == 0 }
    }

    private companion object {
        const val NO_APP_ID = "a saved flow names the app it tests: write `appId` in its header"
        const val FLOW_SHAPE = "a flow is a header, a line of `---` and a list of commands, or a list of commands alone"
    }
}
