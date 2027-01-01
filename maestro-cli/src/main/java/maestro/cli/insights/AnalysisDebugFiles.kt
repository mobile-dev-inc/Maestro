package maestro.cli.insights

import java.nio.file.Path

/** The files of a run that `ApiClient.analyze` sends for analysis. */
data class AnalysisDebugFiles(
    val screenshots: List<AnalysisScreenshot>,
    val logs: List<AnalysisLog>,
    val commands: List<AnalysisLog>,
)

data class AnalysisScreenshot (
    val data: ByteArray,
    val path: Path,
)

data class AnalysisLog (
    val data: ByteArray,
    val path: Path,
)
