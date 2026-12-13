package maestro.cli.insights

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import maestro.cli.CliError
import maestro.cli.api.ApiClient
import maestro.cli.auth.Auth
import maestro.cli.report.HtmlInsightsAnalysisReporter
import maestro.cli.util.PrintUtils
import maestro.utils.TempFileHandler
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Locale

/**
 * The analysis of a run made with `maestro test --analyze`: Maestro Cloud reads the run's screenshots, the
 * commands it ran and its log, and says what it makes of them.
 *
 * Which of the run's files those are is the engine's to know. It is started with [engineProperties], which
 * name a file to it, and when the run is over it has listed them there, with the folder the run kept its
 * output in. A run that did not get to its end lists nothing, and is not analysed.
 *
 * The listing is an arrangement with the engine whose `test` has `--analyze`, and no part of the engine API.
 */
internal class TestAnalysis(
    private val client: ApiClient,
    private val apiKey: String?,
    private val auth: Auth = Auth(client),
) : Closeable {

    private val temp = TempFileHandler()
    private val listing: Path = temp.createTempFile("analysis", ".json").toPath()

    /** The system properties to start the engine's JVM with. */
    val engineProperties: Map<String, String> = mapOf(LISTING_PROPERTY to listing.toString())

    /** Has the run analysed, once the engine has exited, and says where the report is. */
    fun analyze() {
        if (Files.size(listing) == 0L) return
        val listed = Json.parseToJsonElement(Files.readString(listing)).jsonObject
        val debugOutputPath = Paths.get(listed.getValue("dir").let { (it as JsonPrimitive).content })
        val debugFiles = AnalysisDebugFiles(
            screenshots = listed.paths("screenshots").map { AnalysisScreenshot(data = Files.readAllBytes(it), path = it) },
            logs = listed.paths("logs").map { AnalysisLog(data = Files.readAllBytes(it), path = it) },
            commands = listed.paths("commands").map { AnalysisLog(data = Files.readAllBytes(it), path = it) },
        )
        analyze(debugOutputPath, debugFiles)
    }

    /** Has a run that the client made itself analysed: [debugOutputPath] is the folder it kept its output in. */
    fun analyze(debugOutputPath: Path) {
        val debugFiles = AnalysisFiles.of(debugOutputPath)
        if (debugFiles == null) {
            PrintUtils.warn("No screenshots or debug artifacts found for analysis.")
            return
        }
        analyze(debugOutputPath, debugFiles)
    }

    private fun analyze(debugOutputPath: Path, debugFiles: AnalysisDebugFiles) {
        val authToken = auth.getAuthToken(apiKey)
        if (authToken == null) throw CliError("Failed to get authentication token")

        PrintUtils.info("\n\uD83D\uDD0E Analyzing Flow(s)...")

        try {
            val response = client.analyze(authToken, debugFiles)

            if (response.htmlReport.isNullOrEmpty()) {
                PrintUtils.info(response.output)
                return
            }

            val outputFilePath = HtmlInsightsAnalysisReporter().report(response.htmlReport, debugOutputPath)
            val os = System.getProperty("os.name").lowercase(Locale.getDefault())

            val formattedOutput = response.output.replace(
                "{{outputFilePath}}",
                "file:${if (os.contains("win")) "///" else "//"}${outputFilePath}\n"
            )

            PrintUtils.info(formattedOutput)
        } catch (error: CliError) {
            PrintUtils.err("Unexpected error while analyzing Flow(s): ${error.message}")
        }
    }

    override fun close() = temp.close()

    private fun JsonObject.paths(key: String): List<Path> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.map { Paths.get(it) }

    companion object {
        /** The system property that names, to the engine, the file to list a run's files in. */
        const val LISTING_PROPERTY = "maestro.analysisFiles"
    }
}
