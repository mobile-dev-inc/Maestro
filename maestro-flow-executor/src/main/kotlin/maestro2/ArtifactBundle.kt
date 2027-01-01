package maestro.flowexecutor.maestro2

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import maestro.utils.artifacts.ArtifactCollector
import maestro.utils.artifacts.ArtifactEntry
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import maestro.utils.artifacts.ArtifactManifestWriter
import maestro.utils.artifacts.BundleLayout
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Reads the bundle `Orchestra` left in an execution's output directory, and writes the manifest when
 * `Orchestra` did not.
 *
 * `Orchestra` writes the bundle and `manifest.json` itself. It writes no manifest when it never ran, because
 * the flow did not load or an option could not be used, and when it failed before it started the flow. The
 * contract wants a manifest in every case, listing what is in the directory.
 */
internal class ArtifactBundle(private val outputDir: Path) {

    /**
     * The manifest in the output directory, as read from the file. If there is none, one is written first
     * that lists what the directory holds. What is returned is always what the file says, so a listener that
     * reads the file sees the result's artifacts.
     */
    fun manifest(): ArtifactManifest = read() ?: run {
        writeFromDirectory()
        read() ?: ArtifactManifest()
    }

    /** Every file [manifest] lists, with the entry that lists it. An entry with a count is a folder, and lists every file under it. */
    fun listedFiles(manifest: ArtifactManifest): List<Pair<String, ArtifactEntry>> = manifest.entries.flatMap { entry ->
        if (entry.count == null) {
            listOf(entry.relativePath to entry)
        } else {
            filesUnder(outputDir.resolve(entry.relativePath)).map { "${entry.relativePath}/$it" to entry }
        }
    }

    /**
     * The files each of `Orchestra`'s sequence numbers wrote, by path relative to the output directory, read
     * from `commands.json`. It holds the same lists as the result `Orchestra` returns, and is what is left
     * when `Orchestra` threw and returned none. Empty when the file is not there or does not read.
     */
    fun sequenceNumbersOfFiles(): Map<String, Int> {
        val file = outputDir.resolve(BundleLayout.COMMANDS_JSON)
        if (!Files.isRegularFile(file)) return emptyMap()
        return try {
            mapper.readTree(file.toFile()).flatMap { step ->
                val metadata = step.path("metadata")
                val sequenceNumber = metadata.path("sequenceNumber").asInt(0)
                metadata.path("artifacts").map { it.path("path").asText() to sequenceNumber }
            }.toMap()
        } catch (unreadable: IOException) {
            logger.warn("Could not read {}. Its files are announced without a step.", file, unreadable)
            emptyMap()
        }
    }

    private fun read(): ArtifactManifest? {
        val file = outputDir.resolve(BundleLayout.MANIFEST_JSON)
        if (!Files.isRegularFile(file)) return null
        return try {
            mapper.readValue<ArtifactManifest>(file.toFile())
        } catch (unreadable: IOException) {
            logger.warn("Could not read {}. It is written again from what the directory holds.", file, unreadable)
            null
        }
    }

    /**
     * Writes a manifest that lists what the directory holds, with the shared collector and writer. Each
     * file's kind is read from where `Orchestra` puts files of that kind. A file anywhere else is not one
     * `Orchestra` writes, so its kind is not known: it is left out and logged, which is better than listing it
     * as something it is not. A file that is gone by the time it is listed is left out too, and does not
     * keep the rest from being listed.
     */
    private fun writeFromDirectory() {
        try {
            Files.createDirectories(outputDir)
            val collector = ArtifactCollector(outputDir)
            for (relativePath in filesUnder(outputDir).sorted()) {
                if (relativePath == BundleLayout.MANIFEST_JSON) continue
                val kind = kindOf(relativePath)
                if (kind == null) {
                    logger.warn("{} in {} is not a file of the artifact bundle. The manifest does not list it.", relativePath, outputDir)
                } else {
                    adopt(collector, kind, relativePath)
                }
            }
            ArtifactManifestWriter.write(outputDir, collector.manifest())
        } catch (failed: IOException) {
            logger.warn("Could not write the manifest in {}", outputDir, failed)
        }
    }

    /** Lists one file. A file that cannot be listed is logged and left out, and the files after it are still listed. */
    private fun adopt(collector: ArtifactCollector, kind: Pair<ArtifactKind, ArtifactFormat>, relativePath: String) {
        try {
            collector.adopt(kind.first, relativePath, kind.second)
        } catch (notListed: IOException) {
            logger.warn("Could not list {} in {}. The manifest leaves it out.", relativePath, outputDir, notListed)
        } catch (notListed: IllegalArgumentException) {
            // What the collector throws for a path it cannot place under the directory.
            logger.warn("Could not list {} in {}. The manifest leaves it out.", relativePath, outputDir, notListed)
        }
    }

    private fun kindOf(relativePath: String): Pair<ArtifactKind, ArtifactFormat>? = when {
        relativePath == BundleLayout.COMMANDS_JSON -> ArtifactKind.COMMAND_METADATA to ArtifactFormat.JSON
        relativePath == BundleLayout.MAESTRO_LOG -> ArtifactKind.MAESTRO_LOG to ArtifactFormat.TXT
        relativePath == BundleLayout.SCREEN_RECORDING -> ArtifactKind.SCREEN_RECORDING to ArtifactFormat.MP4
        relativePath.isIn(BundleLayout.LOGS_DIR) -> ArtifactKind.DEVICE_LOG to ArtifactFormat.TXT
        relativePath.isIn(BundleLayout.STEP_SCREENSHOTS_DIR) -> ArtifactKind.SCREENSHOT to ArtifactFormat.PNG
        relativePath.isIn(BundleLayout.SCREEN_HIERARCHY_DIR) -> ArtifactKind.SCREEN_HIERARCHY to ArtifactFormat.JSON
        relativePath.isIn(BundleLayout.TAKE_SCREENSHOT_DIR) -> ArtifactKind.TAKE_SCREENSHOT to ArtifactFormat.PNG
        relativePath.isIn(BundleLayout.START_RECORDING_DIR) -> ArtifactKind.START_SCREEN_RECORDING to ArtifactFormat.MP4
        relativePath.isIn(BundleLayout.SCREENSHOT_DIFF_DIR) -> ArtifactKind.SCREENSHOT_DIFF to ArtifactFormat.PNG
        relativePath.isIn(BundleLayout.AI_ANALYSIS_DIR) -> ArtifactKind.AI_ANALYSIS to ArtifactFormat.PNG
        else -> null
    }

    private fun String.isIn(folder: String) = startsWith("$folder/")

    /**
     * Every regular file under [dir], at any depth, as a path relative to it with `/` between segments. A
     * folder or file that cannot be read is logged and left out, and the rest is still returned: the end of an
     * execution must not fail over one unreadable folder.
     */
    private fun filesUnder(dir: Path): List<String> {
        if (!Files.isDirectory(dir)) return emptyList()
        val files = mutableListOf<String>()
        val visitor = object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) files += dir.relativize(file).joinToString("/")
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, unreadable: IOException): FileVisitResult {
                logger.warn("Could not read {} in {}. Nothing under it is listed or announced.", file, dir, unreadable)
                return FileVisitResult.CONTINUE
            }
        }
        try {
            Files.walkFileTree(dir, visitor)
        } catch (unreadable: IOException) {
            logger.warn("Could not read all of {}. What was read of it is still listed.", dir, unreadable)
        }
        return files
    }

    private companion object {
        val logger = LoggerFactory.getLogger(ArtifactBundle::class.java)

        /** Unknown properties are ignored, because `manifest.json` starts with `$schema`. */
        val mapper = jacksonObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    }
}
