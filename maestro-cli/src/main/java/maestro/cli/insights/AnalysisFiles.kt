package maestro.cli.insights

import com.github.romankh3.image.comparison.ImageComparisonUtil
import java.nio.file.Files
import java.nio.file.Path
import java.util.stream.Collectors

/**
 * The files of a run that an analysis of it reads: its screenshots, less those that look like one already
 * kept, the commands it ran, and its log.
 */
internal object AnalysisFiles {

    private const val SCREENSHOTS_DIFFERENCE_THRESHOLD = 5.0

    /** The files in [folder], where a run kept its output, or null when it left none. */
    fun of(folder: Path): AnalysisDebugFiles? {
        val dir = folder.toAbsolutePath().normalize()
        val files = Files.walk(dir).use { it.filter(Files::isRegularFile).collect(Collectors.toList()) }
        if (files.isEmpty()) return null

        val screenshots = mutableListOf<Path>()
        val commands = mutableListOf<Path>()
        val logs = mutableListOf<Path>()
        files.forEach { path ->
            val fileName = path.fileName.toString().lowercase()
            when {
                fileName.endsWith(".png") || fileName.endsWith(".jpg") || fileName.endsWith(".jpeg") -> screenshots.add(path)
                fileName.startsWith("commands") -> commands.add(path)
                fileName == "maestro.log" -> logs.add(path)
            }
        }

        return AnalysisDebugFiles(
            screenshots = withoutLookalikes(screenshots).map { AnalysisScreenshot(data = Files.readAllBytes(it), path = it) },
            logs = logs.map { AnalysisLog(data = Files.readAllBytes(it), path = it) },
            commands = commands.map { AnalysisLog(data = Files.readAllBytes(it), path = it) },
        )
    }

    private fun withoutLookalikes(screenshots: List<Path>): List<Path> {
        val kept = mutableListOf<Path>()
        for (screenshot in screenshots) {
            val looksLikeOneKept = kept.any { other ->
                val difference = ImageComparisonUtil.getDifferencePercent(
                    ImageComparisonUtil.readImageFromResources(other.toString()),
                    ImageComparisonUtil.readImageFromResources(screenshot.toString()),
                )
                difference <= SCREENSHOTS_DIFFERENCE_THRESHOLD
            }
            if (!looksLikeOneKept) kept.add(screenshot)
        }
        return kept
    }
}
