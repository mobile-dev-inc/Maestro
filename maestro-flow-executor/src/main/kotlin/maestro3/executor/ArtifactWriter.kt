package maestro.flowexecutor.maestro3.executor

import maestro.flowexecutor.maestro3.interpreter.ArtifactSink
import maestro.flowexecutor.maestro3.interpreter.ArtifactWrite
import maestro.utils.artifacts.ArtifactFormat
import maestro.utils.artifacts.ArtifactKind
import maestro.utils.artifacts.ArtifactManifest
import java.nio.file.Path

/**
 * Puts the files an execution produces in the bundle, lists each in the manifest, and announces each once it is
 * complete. It is the only code that writes to the output directory.
 *
 * Constructing one touches no file and cannot throw: the output directory is first used by [write], [finish]
 * or [writeManifestOnly], so the execution builds it before it is ready to catch anything.
 *
 * Not built yet: every file is rejected as "not built", and the manifest is empty and is not written.
 *
 * @param outputDir the execution's output directory, which exists and is empty.
 * @param announce told about each file once it is complete, with the step it belongs to, if any.
 */
@Suppress("UnusedPrivateProperty", "UnusedParameter") // Not built yet. The signatures are the final ones.
internal class ArtifactWriter(
    outputDir: Path,
    private val announce: suspend (stepId: Int?, kind: ArtifactKind, relativePath: String) -> Unit,
) : ArtifactSink {

    /** Registers what has to be complete before the manifest is written, such as the log. */
    fun beforeManifest(action: suspend () -> Unit) = Unit

    override suspend fun write(stepId: Int?, kind: ArtifactKind, format: ArtifactFormat, name: String, bytes: ByteArray): ArtifactWrite =
        ArtifactWrite.NameRejected("not built")

    override suspend fun finish(): ArtifactManifest = ArtifactManifest()

    /**
     * Writes the manifest with what was collected and does nothing that was registered to go before it. It is
     * the last resort for when [finish] threw.
     */
    fun writeManifestOnly(): ArtifactManifest = ArtifactManifest()
}
