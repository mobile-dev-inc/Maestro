package maestro.flowexecutor.maestro2

import maestro.flowexecutor.contract.CommandIds
import maestro.flowexecutor.contract.CommandInfo
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInfo
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.orchestra.AddMediaCommand
import maestro.orchestra.ApplyConfigurationCommand
import maestro.orchestra.DefineVariablesCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.MaestroConfig
import maestro.orchestra.RepeatCommand
import maestro.orchestra.RetryCommand
import maestro.orchestra.RunFlowCommand
import maestro.orchestra.RunScriptCommand
import maestro.orchestra.error.SyntaxProblem
import maestro.orchestra.yaml.FlowParseException
import maestro.orchestra.yaml.MaestroFlowParser
import maestro.orchestra.yaml.YamlCommandReader
import maestro.utils.FileAccessScope
import maestro.utils.PathOutsideScope
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.IdentityHashMap
import kotlin.io.path.nameWithoutExtension

/**
 * A flow as the Maestro 2 parser loaded it, with the description the contract gives of it.
 *
 * @property info what `readFlow` returns.
 * @property commands the parser's list: the configuration command, a variables command when the flow has an
 * `env`, then the flow's commands.
 * @property written the [CommandInfo] of every command that is written in a file, by the command object
 * itself. `MaestroCommand` compares equal to any command with the same content, wherever it is written, so
 * the lookup is by identity. A command the parser inserted is not in it.
 * @property scope the workspace root, as the parser and `Orchestra` take it.
 */
internal class LoadedFlow(
    val info: FlowInfo,
    val commands: List<MaestroCommand>,
    val written: IdentityHashMap<MaestroCommand, CommandInfo>,
    val scope: FileAccessScope,
)

/**
 * Loads a flow with the Maestro 2 parser and describes it. `readFlow` and `execute` both start here, and
 * nothing is kept between two loads, so they give the same command ids without sharing state.
 */
internal object FlowLoader {

    /**
     * @throws InvalidFlowException when the flow does not load, with every problem the parser's check found.
     */
    fun load(flowFile: FlowFile): LoadedFlow {
        val path = flowFile.path.toAbsolutePath().normalize()
        val scope = scopeFor(flowFile, path)
        val text = flowFile.text ?: try {
            Files.readString(path)
        } catch (unreadable: IOException) {
            throw invalid("flow-file-unreadable", "The flow file cannot be read: $unreadable", path)
        }

        // The check reports every problem, each with its file and line. Loading reports only the first.
        val problems = YamlCommandReader.checkSyntaxReportingAllProblems(text, path, snippet = false, scope = scope)
        if (problems.isNotEmpty()) throw InvalidFlowException(problems.map { it.toDiagnostic() })

        val commands = parse(path, text, scope)
        val describer = Describer(scope)
        return LoadedFlow(describer.topLevelFlow(flowFile.path, path, commands), commands, describer.written, scope)
    }

    /**
     * The workspace root as a scope. A flow file outside it does not load: the comparison is by real path, so
     * a flow file that is a link to somewhere outside the root is outside it too.
     */
    private fun scopeFor(flowFile: FlowFile, path: Path): FileAccessScope {
        val scope = try {
            FileAccessScope.under(flowFile.workspaceRoot)
        } catch (missing: IOException) {
            throw invalid("workspace-root-unreadable", "The workspace root ${flowFile.workspaceRoot} cannot be read: $missing", path)
        }
        try {
            scope.resolve(path.parent ?: path, path.toString())
        } catch (expectedOutside: PathOutsideScope) {
            throw invalid("flow-path-outside-workspace", outsideRoot(path, flowFile.workspaceRoot), path)
        }
        return scope
    }

    /**
     * Says that a flow file is outside the root. A file whose path is written inside the root is only outside
     * it because a link on the way leads out, so the message says where the file really is.
     */
    private fun outsideRoot(path: Path, root: Path): String {
        val writtenInsideRoot = path.startsWith(root.toAbsolutePath().normalize())
        val real = try {
            path.toRealPath()
        } catch (expectedUnreadable: IOException) {
            path
        }
        return if (writtenInsideRoot && real != path) {
            "The flow file $path is really at $real, which is outside the workspace root $root"
        } else {
            "The flow file is outside the workspace root $root: $path"
        }
    }

    /**
     * The check above has already loaded the text once, so this is not expected to throw. If it does, the one
     * problem the parser names is the diagnostic.
     */
    private fun parse(path: Path, text: String, scope: FileAccessScope): List<MaestroCommand> {
        @Suppress("TooGenericExceptionCaught") // The parser wraps what it throws in several ways, a stack overflow included.
        try {
            return MaestroFlowParser.parseFlow(path, text, scope)
        } catch (thrown: Throwable) {
            throw InvalidFlowException(listOf(diagnosticOf(thrown, path)))
        }
    }

    private fun diagnosticOf(thrown: Throwable, path: Path): Diagnostic {
        val parseError = generateSequence(thrown) { it.cause }.filterIsInstance<FlowParseException>().firstOrNull()
        return when {
            parseError != null -> Diagnostic(
                code = SyntaxProblem.codeOf(parseError.title),
                message = oneLine("${parseError.title}: ${parseError.errorMessage}"),
                file = parseError.contentPath,
                line = parseError.location.lineNr.coerceAtLeast(1),
                column = parseError.location.columnNr.takeIf { it > 0 },
            )
            thrown is PathOutsideScope ->
                Diagnostic("flow-path-outside-workspace", "The flow refers to a path outside the workspace root: ${thrown.path}", path, 1, null)
            else -> Diagnostic("parsing-failed", oneLine(thrown.message ?: thrown.toString()), path, 1, null)
        }
    }

    private fun SyntaxProblem.toDiagnostic() = Diagnostic(
        code = code,
        message = oneLine("$title: $message"),
        file = file,
        line = line.coerceAtLeast(1),
        column = column.takeIf { it > 0 },
    )

    /** The parser's messages span lines and hold examples. A diagnostic is printed on one line, so line breaks become spaces. */
    private fun oneLine(message: String): String = message.trim().replace(WHITESPACE, " ")

    private fun invalid(code: String, message: String, path: Path) =
        InvalidFlowException(listOf(Diagnostic(code, message, path, 1, null)))

    private val WHITESPACE = Regex("""\s+""")
}

/**
 * Walks the parser's command tree and describes each command that is written in a file.
 *
 * A command's id says where it is, so the ids are built on the way down with [CommandIds]. The parser
 * inserts commands of its own, a configuration command and a variables command for each `env`, into the
 * same lists. Those are skipped before positions are counted, so they take no index.
 */
private class Describer(private val scope: FileAccessScope) {

    val written = IdentityHashMap<MaestroCommand, CommandInfo>()

    /**
     * @param given the flow's path as the caller gave it, which names the flow when its config does not.
     * @param path the same path, absolute and normalized, which is where its commands say they are written.
     */
    fun topLevelFlow(given: Path, path: Path, commands: List<MaestroCommand>): FlowInfo {
        val files = LinkedHashSet<Path>()
        return flow(given.nameWithoutExtension, YamlCommandReader.getConfig(commands), commands, path, files) { list, index ->
            CommandIds.inFlow(list, index)
        }
    }

    /**
     * @param hooks the config whose hooks `Orchestra` executes for this flow. For the top-level flow that is
     * the config of its configuration command. For a subflow it is the config on the command that runs it.
     * @param files collects the files this flow depends on.
     */
    private fun flow(
        nameOfFile: String,
        hooks: MaestroConfig?,
        commands: List<MaestroCommand>,
        file: Path,
        files: MutableSet<Path>,
        idOf: (CommandIds.FlowList, Int) -> String,
    ): FlowInfo {
        val onFlowStart =
            commands(hooks?.onFlowStart?.commands.orEmpty(), file, files) { idOf(CommandIds.FlowList.OnFlowStart, it) }
        val body = commands(commands, file, files) { idOf(CommandIds.FlowList.Commands, it) }
        val onFlowComplete =
            commands(hooks?.onFlowComplete?.commands.orEmpty(), file, files) { idOf(CommandIds.FlowList.OnFlowComplete, it) }
        return FlowInfo(
            name = hooks?.name ?: nameOfFile,
            tags = hooks?.tags.orEmpty(),
            appId = hooks?.appId,
            properties = hooks?.properties.orEmpty(),
            files = files.toList(),
            // The Maestro 2 parser has no notion of a warning: a flow loads or it does not.
            warnings = emptyList(),
            onFlowStart = onFlowStart,
            commands = body,
            onFlowComplete = onFlowComplete,
        )
    }

    private fun commands(list: List<MaestroCommand>, file: Path, files: MutableSet<Path>, idOf: (Int) -> String): List<CommandInfo> =
        list.filter { isWritten(it) }.mapIndexed { index, command -> command(command, idOf(index), file, files) }

    private fun command(command: MaestroCommand, id: String, containingFile: Path, files: MutableSet<Path>): CommandInfo {
        val source = checkNotNull(command.sourceInfo)
        val file = source.path?.let { Paths.get(it) } ?: containingFile
        var subcommands = emptyList<CommandInfo>()
        var subflow: FlowInfo? = null
        when (val inner = command.asCommand()) {
            is RepeatCommand -> subcommands = inside(inner.commands, id, file, files)
            // A runFlow or a retry names a file, and then holds that file's commands, or holds inline commands.
            is RunFlowCommand -> when (val target = inner.sourceDescription) {
                null -> subcommands = inside(inner.commands, id, file, files)
                else -> subflow = subflow(target, inner.config, inner.commands, id, file, files)
            }
            is RetryCommand -> when (val target = inner.sourceDescription) {
                null -> subcommands = inside(inner.commands, id, file, files)
                else -> subflow = subflow(target, inner.config, inner.commands, id, file, files)
            }
            is RunScriptCommand -> files.add(referenced(file, inner.sourceDescription))
            is AddMediaCommand -> files.addAll(inner.mediaPaths.map { Paths.get(it) })
            else -> Unit
        }
        return CommandInfo(
            id = id,
            name = nameOf(command),
            description = command.description(),
            file = file,
            startLine = source.startLine,
            endLine = source.endLine,
            subcommands = subcommands,
            subflow = subflow,
        ).also { written[command] = it }
    }

    /** The commands written inside a `repeat`, a `retry` or a `runFlow` with inline commands. */
    private fun inside(commands: List<MaestroCommand>, id: String, file: Path, files: MutableSet<Path>): List<CommandInfo> =
        commands(commands, file, files) { CommandIds.subcommand(id, it) }

    /** The file a `runFlow` or a `retry` runs, described as a flow of its own with its own hooks. */
    private fun subflow(
        target: String,
        config: MaestroConfig?,
        commands: List<MaestroCommand>,
        id: String,
        referrer: Path,
        files: MutableSet<Path>,
    ): FlowInfo {
        val file = referenced(referrer, target)
        val own = LinkedHashSet<Path>()
        val info =
            flow(file.nameWithoutExtension, config, commands, file, own) { list, index -> CommandIds.inSubflow(id, list, index) }
        files.add(file)
        files.addAll(own)
        return info
    }

    /** Where a reference written in [referrer] leads, resolved as the parser resolved it when it loaded the flow. */
    private fun referenced(referrer: Path, reference: String): Path = scope.resolve(referrer.parent ?: referrer, reference)

    /**
     * The command's name as the file writes it, such as `tapOn`: the first key of the command's own text. A
     * command with no text to read is named by its class.
     */
    private fun nameOf(command: MaestroCommand): String {
        val source = command.sourceInfo
        val writtenName = source?.let {
            FIRST_KEY.matchAt(it.source, it.startOffset.coerceIn(0, it.source.length))
        }?.groupValues?.get(1)
        return writtenName
            ?: command.asCommand()?.let { it::class.simpleName }?.removeSuffix("Command")?.replaceFirstChar(Char::lowercaseChar)
            ?: "unknown"
    }

    private companion object {
        /**
         * A command is written in a file when it has a place in one. The parser gives none to the two commands
         * only it creates: the configuration command, and the variables command it puts in front of a flow or
         * of inline commands that have an `env`. The check of the class keeps those two out if a later parser
         * gives them a place.
         */
        fun isWritten(command: MaestroCommand): Boolean {
            val inner = command.asCommand()
            return command.sourceInfo != null && inner !is ApplyConfigurationCommand && inner !is DefineVariablesCommand
        }

        /** The key a command starts with, after the list dash and an opening brace or quote: `tapOn` in `- tapOn: Log in`. */
        val FIRST_KEY = Regex("""[-\s{"']*([A-Za-z][A-Za-z0-9]*)""")
    }
}
