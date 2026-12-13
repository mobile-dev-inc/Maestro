package maestro.cli.insights

import maestro.cli.CliError
import maestro.cli.api.ApiClient
import maestro.cli.auth.Auth
import maestro.cli.report.HtmlInsightsAnalysisReporter
import maestro.cli.util.PrintUtils
import java.nio.file.Path
import java.util.Locale

/**
 * The analysis of a run made with `maestro test --analyze`: Maestro Cloud reads the run's screenshots, the
 * commands it ran and its log, and says what it makes of them. Which of the files a run left those are is
 * for [AnalysisFiles] to say.
 */
internal class TestAnalysis(
    private val client: ApiClient,
    private val apiKey: String?,
    private val auth: Auth = Auth(client),
) {

    /** Has the run analysed whose output is in [debugOutputPath], and says where the report is. */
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

}
