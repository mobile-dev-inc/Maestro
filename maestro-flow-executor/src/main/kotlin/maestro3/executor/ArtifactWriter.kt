package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.ArtifactWrite
import maestro.utils.artifacts.ArtifactCollector
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import maestro.utils.artifacts.ArtifactManifestWriter
import maestro.utils.artifacts.BundleLayout
import maestro.utils.artifacts.InvalidArtifactPathException
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * Puts the files an execution produces in the bundle, lists each in the manifest, and announces each once it is
 * complete. It is the only code that writes to the output directory.
 *
 * Every file is allocated through the collector the bundle's other writers use, so the manifest lists exactly
 * what was written, in the layout they share.
 *
 * Constructing one touches no file and cannot throw: the output directory is first used by [write], [finish]
 * or [writeManifestOnly], so the execution builds it before it is ready to catch anything.
 *
 * It is used by one coroutine at a time, as the collector is.
 *
 * @param outputDir the execution's output directory, which exists and is empty.
 * @param announce told about each file once it is complete, with the step it belongs to, if any.
 */
internal class ArtifactWriter(
    private val outputDir: Path,
    private val announce: suspend (stepId: Int?, kind: ArtifactKind, relativePath: String) -> Unit,
) : ArtifactSink {
    /** The output directory as the collector names it, which is what a file's path in the bundle is counted from. */
    private val root by lazy { outputDir.toFile().canonicalFile.toPath() }
    private val collector by lazy { ArtifactCollector(root) }
    private val actionsBeforeManifest = mutableListOf<suspend () -> Unit>()
    private var finished: ArtifactManifest? = null

    /** Registers what has to be complete before the manifest is written, such as the log. */
    fun beforeManifest(action: suspend () -> Unit) {
        actionsBeforeManifest += action
    }

    /**
     * Nothing can suspend between the file being listed and its bytes being there, so a cancel cannot leave a
     * file that is listed and was never announced: the announcement is sent whole once it has started.
     */
    override suspend fun write(stepId: Int?, kind: ArtifactKind, format: ArtifactFormat, name: String, bytes: ByteArray): ArtifactWrite {
        val file = try {
            allocate(stepId, kind, format, name)
        } catch (refused: InvalidArtifactPathException) {
            return ArtifactWrite.NameRejected(refused.message.orEmpty())
        }
        Files.write(file.toPath(), bytes)
        val relativePath = root.relativize(file.toPath()).joinToString("/")
        announce(stepId, kind, relativePath)
        return ArtifactWrite.Written(relativePath)
    }

    /**
     * Does what was registered, in the order it was registered, then writes the manifest. Once that is done,
     * another call does none of it again and gives the manifest that was written.
     */
    override suspend fun finish(): ArtifactManifest {
        finished?.let { return it }
        actionsBeforeManifest.forEach { it() }
        return writeManifestOnly().also { finished = it }
    }

    /**
     * Writes the manifest with what was collected and does nothing that was registered to go before it. It is
     * the last resort for when [finish] threw or was cut off, and [finish] is not called after it.
     */
    fun writeManifestOnly(): ArtifactManifest {
        val manifest = collector.manifest()
        ArtifactManifestWriter.write(outputDir, manifest)
        return manifest
    }

    /**
     * Where a file of [kind] goes. Only a file a command names can be refused for its name: it has to land in
     * the folder the bundle keeps for that command.
     *
     * A name a command gives does not overwrite a file that is there: the second file of a name is `name-2`,
     * the third `name-3`. So every file is written once, and is announced once.
     */
    private fun allocate(stepId: Int?, kind: ArtifactKind, format: ArtifactFormat, name: String): File =
        when (kind) {
            ArtifactKind.TAKE_SCREENSHOT -> generateSequence(1) { it + 1 }
                .map { nth -> if (nth == 1) name else "$name-$nth" }
                .map { collector.allocateCommandOutput(kind, it + BundleLayout.SCREENSHOT_EXTENSION, TAKE_SCREENSHOT_COMMAND, stepId) }
                .first { !it.exists() }
            ArtifactKind.SCREENSHOT ->
                collector.allocate(kind, format, "${BundleLayout.STEP_SCREENSHOTS_DIR}/$name${BundleLayout.SCREENSHOT_EXTENSION}")
            ArtifactKind.SCREEN_HIERARCHY -> collector.allocate(kind, format, "${BundleLayout.SCREEN_HIERARCHY_DIR}/$name.json")
            ArtifactKind.MAESTRO_LOG -> collector.allocate(kind, format, BundleLayout.MAESTRO_LOG)
            else -> error("Nothing in this executor writes a file of the kind $kind")
        }

    private companion object {
        const val TAKE_SCREENSHOT_COMMAND = "takeScreenshot"
    }
}
