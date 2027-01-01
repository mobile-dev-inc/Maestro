package maestro.utils.artifacts

import com.fasterxml.jackson.annotation.JsonInclude
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.io.File
import java.nio.file.Path
import kotlin.io.path.absolutePathString

/** Writes a bundle's `manifest.json`. */
object ArtifactManifestWriter {

    /**
     * Omits nulls/empties (NON_EMPTY), so an entry carries only the fields it has. Keep this configured
     * the same as the mapper in `maestro-orchestra`'s `TestOutputWriter`, so `manifest.json` and
     * `commands.json` are formatted alike.
     */
    private val mapper = jacksonObjectMapper()
        .setSerializationInclusion(JsonInclude.Include.NON_NULL)
        .setSerializationInclusion(JsonInclude.Include.NON_EMPTY)

    private val writer = mapper.writerWithDefaultPrettyPrinter()

    /**
     * Writes [manifest] to [artifactsDir]/manifest.json with a leading `$schema`
     * ([ArtifactManifest.SCHEMA_URL]) so it stays self-describing wherever it ends up.
     */
    fun write(artifactsDir: Path, manifest: ArtifactManifest) {
        val tree = mapper.valueToTree<ObjectNode>(manifest)
        val withSchema = mapper.createObjectNode()
            .put("\$schema", ArtifactManifest.SCHEMA_URL)
            .setAll<ObjectNode>(tree)
        File(artifactsDir.absolutePathString(), BundleLayout.MANIFEST_JSON)
            .writeText(writer.writeValueAsString(withSchema))
    }
}
