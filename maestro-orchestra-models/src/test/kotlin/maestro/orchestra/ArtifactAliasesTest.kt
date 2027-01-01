package maestro.orchestra

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * The artifact manifest types live in `maestro-utils`. Code that uses them through their old
 * names in `maestro.orchestra` must keep compiling and behaving the same.
 */
class ArtifactAliasesTest {

    @Test
    fun `the old names are the types in maestro-utils`() {
        assertThat(ArtifactManifest::class.java.name).isEqualTo("maestro.utils.artifacts.ArtifactManifest")
        assertThat(ArtifactEntry::class.java.name).isEqualTo("maestro.utils.artifacts.ArtifactEntry")
        assertThat(ArtifactKind::class.java.name).isEqualTo("maestro.utils.artifacts.ArtifactKind")
        assertThat(ArtifactFormat::class.java.name).isEqualTo("maestro.utils.artifacts.ArtifactFormat")
    }

    @Test
    fun `constructors, enum constants and companion constants work through the old names`() {
        val entry = ArtifactEntry(kind = ArtifactKind.SCREENSHOT, format = ArtifactFormat.PNG, relativePath = "screenshots", count = 1)
        val manifest = ArtifactManifest(entries = listOf(entry))

        assertThat(manifest.entries.single().kind).isEqualTo(ArtifactKind.valueOf("SCREENSHOT"))
        assertThat(ArtifactKind.entries).hasSize(12)
        assertThat(ArtifactFormat.entries.map { it.name }).containsExactly("PNG", "MP4", "JSON", "TXT", "HTML").inOrder()
        assertThat(ArtifactEntry.METADATA_STARTED_AT_EPOCH_MS).isEqualTo("startedAtEpochMs")
        assertThat(ArtifactManifest.SCHEMA_URL)
            .isEqualTo("https://storage.googleapis.com/maestro-schemas/artifact-manifest/v1.schema.json")
    }

    @Test
    fun `a manifest is read through the old name`() {
        val decoded = jacksonObjectMapper()
            .readValue<ArtifactManifest>("""{"entries":[{"kind":"MAESTRO_LOG","format":"TXT","relativePath":"logs/maestro.log"}]}""")

        assertThat(decoded).isEqualTo(ArtifactManifest(listOf(ArtifactEntry(ArtifactKind.MAESTRO_LOG, ArtifactFormat.TXT, "logs/maestro.log"))))
    }

    @Test
    fun `the schema is on the classpath of a module that depends only on the models`() {
        assertThat(javaClass.getResourceAsStream(ArtifactManifest.SCHEMA_RESOURCE)).isNotNull()
    }
}
