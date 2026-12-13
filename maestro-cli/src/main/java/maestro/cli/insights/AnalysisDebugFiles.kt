package maestro.cli.insights

import java.nio.file.Path

data class AnalysisScreenshot (
    val data: ByteArray,
    val path: Path,
)

data class AnalysisLog (
    val data: ByteArray,
    val path: Path,
)

data class AnalysisDebugFiles(
    val screenshots: List<AnalysisScreenshot>,
    val logs: List<AnalysisLog>,
    val commands: List<AnalysisLog>,
)
