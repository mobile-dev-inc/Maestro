package maestro.utils.artifacts

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ArtifactManifestWriterTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `write writes exactly these bytes`() {
        val manifest = ArtifactManifest(
            entries = listOf(
                ArtifactEntry(ArtifactKind.SCREENSHOT, ArtifactFormat.PNG, "screenshots", count = 2),
                ArtifactEntry(
                    ArtifactKind.DEVICE_LOG, ArtifactFormat.TXT, "logs/device.log",
                    sizeBytes = 5, metadata = mapOf("source" to "emulator"),
                ),
            ),
        )

        ArtifactManifestWriter.write(tempDir, manifest)

        val written = tempDir.resolve("manifest.json").toFile().readText().replace("\r\n", "\n")
        assertThat(written).isEqualTo(
            """
            {
              "${'$'}schema" : "https://storage.googleapis.com/maestro-schemas/artifact-manifest/v1.schema.json",
              "entries" : [ {
                "kind" : "SCREENSHOT",
                "format" : "PNG",
                "relativePath" : "screenshots",
                "count" : 2
              }, {
                "kind" : "DEVICE_LOG",
                "format" : "TXT",
                "relativePath" : "logs/device.log",
                "sizeBytes" : 5,
                "metadata" : {
                  "source" : "emulator"
                }
              } ]
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `write leaves entries out of an empty manifest`() {
        ArtifactManifestWriter.write(tempDir, ArtifactManifest())

        val written = tempDir.resolve("manifest.json").toFile().readText().replace("\r\n", "\n")
        assertThat(written).isEqualTo(
            "{\n  \"\$schema\" : \"https://storage.googleapis.com/maestro-schemas/artifact-manifest/v1.schema.json\"\n}",
        )
    }
}
