package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class EngineTest {

    @TempDir
    lateinit var dir: Path

    @Test
    fun `reads how to start the engine from its manifest`() {
        Files.writeString(
            dir.resolve("engine.properties"),
            "main-class=maestro.cli.AppKt\njvm-args=--enable-native-access=ALL-UNNAMED -Dsecond=1\n",
        )

        val engine = Engine.load(dir)

        assertThat(engine.mainClass).isEqualTo("maestro.cli.AppKt")
        assertThat(engine.jvmArgs).containsExactly("--enable-native-access=ALL-UNNAMED", "-Dsecond=1").inOrder()
    }

    @Test
    fun `reads which main class serves the engine API, when the engine has one`() {
        Files.writeString(dir.resolve("engine.properties"), "main-class=maestro.cli.AppKt\napi-main-class=maestro.cli.ApiKt\n")
        assertThat(Engine.load(dir).apiMainClass).isEqualTo("maestro.cli.ApiKt")

        Files.writeString(dir.resolve("engine.properties"), "main-class=maestro.cli.AppKt\n")
        assertThat(Engine.load(dir).apiMainClass).isNull()
    }

    @Test
    fun `the classpath is every jar in the directory`() {
        Files.writeString(dir.resolve("engine.properties"), "main-class=maestro.cli.AppKt\n")

        assertThat(Engine.load(dir).classpath).isEqualTo("$dir${File.separator}*")
    }

    @Test
    fun `an engine may need no JVM options`() {
        Files.writeString(dir.resolve("engine.properties"), "main-class=maestro.cli.AppKt\n")

        assertThat(Engine.load(dir).jvmArgs).isEmpty()
    }

    @Test
    fun `a directory without a manifest is not an engine`() {
        val error = assertThrows<Engine.NotInstalled> { Engine.load(dir.resolve("maestro-2")) }

        assertThat(error).hasMessageThat().contains(dir.resolve("maestro-2").toString())
    }

    @Test
    fun `a manifest that names no main class is not an engine`() {
        Files.writeString(dir.resolve("engine.properties"), "jvm-args=-Da=1\n")

        assertThrows<Engine.NotInstalled> { Engine.load(dir) }
    }
}
