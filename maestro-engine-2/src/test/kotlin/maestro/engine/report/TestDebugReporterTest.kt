package maestro.engine.report

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkObject
import maestro.engine.util.EnvUtils
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.pathString


class TestDebugReporterTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `getDebugOutputPath with custom debug output places path under custom root`() {
        TestDebugReporter.install(debugOutputPathAsString = tempDir.pathString, flattenDebugOutput = false, printToConsole = false)

        val path = TestDebugReporter.getDebugOutputPath()

        assertThat(path.startsWith(tempDir.resolve(".maestro/tests"))).isTrue()
    }

    @Test
    fun `getDebugOutputPath with flattenDebugOutput returns the root directly`() {
        TestDebugReporter.install(tempDir.pathString, flattenDebugOutput = true, printToConsole = false)

        assertThat(TestDebugReporter.getDebugOutputPath()).isEqualTo(tempDir)
    }

    @Test
    fun `getDebugOutputPath follows the last install`() {
        val first = Files.createDirectories(tempDir.resolve("first"))
        val second = Files.createDirectories(tempDir.resolve("second"))
        TestDebugReporter.install(debugOutputPathAsString = first.pathString, flattenDebugOutput = true, printToConsole = false)
        assertThat(TestDebugReporter.getDebugOutputPath()).isEqualTo(first)

        TestDebugReporter.install(debugOutputPathAsString = second.pathString, flattenDebugOutput = true, printToConsole = false)

        assertThat(TestDebugReporter.getDebugOutputPath()).isEqualTo(second)
    }

    @Test
    fun `getDebugOutputPath defaults to xdgStateHome when no custom path provided`() {
        val xdgMaestroDir = tempDir.resolve("xdg/maestro")
        mockkObject(EnvUtils)
        try {
            every { EnvUtils.xdgStateHome() } returns xdgMaestroDir

            TestDebugReporter.install(debugOutputPathAsString = null, flattenDebugOutput = false, printToConsole = false)
            val path = TestDebugReporter.getDebugOutputPath()

            assertThat(path.startsWith(xdgMaestroDir.resolve("tests"))).isTrue()
        } finally {
            unmockkObject(EnvUtils)
        }
    }

    @Test
    fun `saveSuggestions should not write ai files when flow has no ai outputs`() {
        val outputDir = Files.createDirectories(tempDir.resolve("debug-output"))

        val outputs = listOf(
            FlowAIOutput(
                flowName = "login_test",
                flowFile = File("flows/login_test.yaml"),
            ),
            FlowAIOutput(
                flowName = "signup_test",
                flowFile = File("flows/signup_test.yaml"),
            ),
        )

        TestDebugReporter.saveSuggestions(outputs, outputDir)

        val files = outputDir.toFile().listFiles()?.map { it.name } ?: emptyList()
        assertThat(files.filter { it.startsWith("ai-") }).isEmpty()
    }

}
