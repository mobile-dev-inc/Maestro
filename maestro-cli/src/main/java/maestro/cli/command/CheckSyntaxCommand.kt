package maestro.cli.command

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import maestro.cli.CliError
import maestro.cli.engine.Engine
import maestro.cli.engine.EngineApi
import maestro.cli.engine.EngineApiException
import maestro.cli.engine.EngineOnly
import maestro.cli.engine.Engines
import maestro.cli.engine.SyntaxReport
import picocli.CommandLine
import java.io.File
import java.nio.file.Paths
import java.util.concurrent.Callable

/**
 * `check-syntax`: has the engine check flow files, and prints its report.
 *
 * What is wrong with a flow, and how that is put, is the engine's to say. The client reads stdin when it is
 * asked to, hands the engine the files as they were named, and exits by how the check went. The engine is
 * the one for the version of Maestro the files are written for. A flow on stdin belongs to no workspace, and
 * is checked as Maestro 2.
 */
@CommandLine.Command(
    name = "check-syntax",
    description = [
        "Check the syntax of Maestro flow files and report every problem found",
        "It does not check the JavaScript inside \${...} or whether a command is supported on a given platform.",
    ],
)
internal class CheckSyntaxCommand(private val engines: Engines) : Callable<Int>, ChoosesEngine {

    override fun engine(): Engine = engines.forFlows(files.filter { it != "-" }.map(::File))

    @CommandLine.Parameters(
        arity = "1..*",
        paramLabel = "<file>",
        description = ["Maestro flow files to check, or \"-\" for stdin"],
    )
    lateinit var files: List<String>

    @EngineOnly(Engine.MAESTRO_2)
    @CommandLine.Option(
        names = ["--format"],
        description = ["Output format: \${COMPLETION-CANDIDATES} (default: \${DEFAULT-VALUE})"],
    )
    var format: Format = Format.TEXT

    enum class Format { TEXT, JSON }

    override fun call(): Int {
        if ("-" in files && files.size > 1) {
            System.err.println("\"-\" (stdin) can't be combined with files")
            return 2
        }
        val stdin = if (files == listOf("-")) System.`in`.readBytes().toString(Charsets.UTF_8) else null

        val engine = engine()
        val report = try {
            EngineApi(engine).use { engineApi ->
                SyntaxReport.ask(
                    engineApi,
                    files = files,
                    cwd = Paths.get("").toAbsolutePath(),
                    stdin = stdin,
                    options = buildJsonObject { put("format", format.name) },
                )
            }
        } catch (e: EngineApiException) {
            throw CliError(e.message.orEmpty())
        }

        print(report.output)
        System.out.flush()
        return when (report.status) {
            SyntaxReport.Status.CLEAN -> 0
            SyntaxReport.Status.PROBLEMS -> 1
            SyntaxReport.Status.UNREADABLE -> 2
        }
    }
}
