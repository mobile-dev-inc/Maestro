package maestro.cli.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class UnpackerTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `unpackTree closes target streams before replacing existing files`() {
        val target = tempDir.resolve("fixture.txt").toFile()
        for (content in listOf("", "simulator binary fixture\n")) {
            target.writeText(content)

            Unpacker.unpackTree("unpacker", tempDir.toFile())

            assertThat(target.readText()).isEqualTo("simulator binary fixture\n")
            assertNoOpenStreams(target)
        }
    }

    private fun assertNoOpenStreams(file: File) {
        val descriptors = Path.of("/proc/self/fd")
        if (!Files.isDirectory(descriptors)) return
        val target = file.canonicalFile.toPath()
        val openStreams = Files.list(descriptors).use { stream ->
            stream.filter { descriptor ->
                runCatching { Files.readSymbolicLink(descriptor) }.getOrNull() == target
            }.count()
        }
        assertThat(openStreams).isEqualTo(0L)
    }
}
