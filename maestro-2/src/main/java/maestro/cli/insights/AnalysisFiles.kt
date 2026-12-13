package maestro.cli.insights

import com.github.romankh3.image.comparison.ImageComparisonUtil
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import maestro.cli.util.PrintUtils
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.stream.Collectors
import kotlin.io.path.absolutePathString
import kotlin.io.path.writeText

/**
 * The files of a run that an analysis of it reads: its screenshots, less those that look like one already
 * kept, the commands it ran, and its log.
 *
 * A run made with `--analyze` is analysed by Maestro Cloud, which the client talks to. The client names a
 * file in the [LISTING] system property, and when the run is over finds there the files to send:
 *
 *     {"dir": "/.../.maestro/tests/2024-01-01_120000", "screenshots": ["..."], "commands": ["..."], "logs": ["..."]}
 *
 * `dir` is the folder the run kept its output in, and the paths are absolute. Nothing is written when the run
 * did not get as far as its end, or left nothing behind.
 *
 * This is an arrangement between the client and this engine, for an option that is this engine's. It is no
 * part of the engine API: an engine whose `test` has no `--analyze` has nothing to do for it.
 */
internal object AnalysisFiles {

    const val LISTING = "maestro.analysisFiles"

    private const val SCREENSHOTS_DIFFERENCE_THRESHOLD = 5.0

    fun list(debugOutputPath: Path) {
        val listing = System.getProperty(LISTING) ?: return

        // As the client reads them, which need not be from the directory this process runs in.
        val dir = debugOutputPath.toAbsolutePath().normalize()
        val files = Files.walk(dir).use { it.filter(Files::isRegularFile).collect(Collectors.toList()) }
        if (files.isEmpty()) {
            PrintUtils.warn("No screenshots or debug artifacts found for analysis.")
            return
        }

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

        val json = buildJsonObject {
            put("dir", dir.toString())
            putJsonArray("screenshots") { withoutLookalikes(screenshots).forEach { add(JsonPrimitive(it.absolutePathString())) } }
            putJsonArray("commands") { commands.forEach { add(JsonPrimitive(it.absolutePathString())) } }
            putJsonArray("logs") { logs.forEach { add(JsonPrimitive(it.absolutePathString())) } }
        }
        Paths.get(listing).writeText(json.toString())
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
