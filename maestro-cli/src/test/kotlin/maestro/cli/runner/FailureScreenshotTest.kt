package maestro.cli.runner

import com.google.common.truth.Truth.assertThat
import maestro.cli.report.TestDebugReporter
import maestro.orchestra.ArtifactKind
import maestro.orchestra.DefineVariablesCommand
import maestro.orchestra.MaestroCommand
import maestro.orchestra.debug.CommandArtifact
import maestro.orchestra.debug.CommandDebugMetadata
import maestro.orchestra.debug.CommandStatus
import maestro.orchestra.debug.FlowDebugOutput
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FailureScreenshotTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `a recovered teardown retry cannot replace the failing attempt's image`() {
        TestDebugReporter.createFlowDir(dir, "Checkout")
        val flow = TestDebugReporter.createFlowDir(dir, "Checkout")
        val reportDir = Files.createDirectory(dir.resolve("reports"))
        val debug = FlowDebugOutput()
        val error = IllegalStateException()
        debug.executedSteps.add(step(CommandStatus.FAILED, "retry.png", error = error))
        debug.executedSteps.add(step(CommandStatus.FAILED, "first.png", 1, IllegalStateException()))
        debug.executedSteps.add(step(CommandStatus.FAILED, "last.png", 1, error))
        debug.executedSteps.add(step(CommandStatus.COMPLETED, "cleanup.png"))
        debug.executedSteps.add(step(CommandStatus.FAILED, "teardown.png", 1, error))
        debug.executedSteps.add(step(CommandStatus.COMPLETED, "recovered.png", 1))
        Files.createFile(flow.resolve("retry.png"))
        Files.createFile(flow.resolve("first.png"))
        Files.createFile(flow.resolve("last.png"))
        Files.createFile(flow.resolve("teardown.png"))

        assertThat(debug.failureScreenshot(flow, reportDir)).isEqualTo("../Checkout-2/last.png")
    }

    @Test
    fun `a subflow with env variables links the failing leaf even when defining variables fails`() {
        val error = IllegalStateException()
        Files.createFile(dir.resolve("parent.png"))
        Files.createFile(dir.resolve("env.png"))
        Files.createFile(dir.resolve("leaf.png"))
        for (status in listOf(CommandStatus.COMPLETED, CommandStatus.FAILED)) {
            val debug = FlowDebugOutput()
            debug.executedSteps.add(step(CommandStatus.FAILED, "parent.png", error = error))
            val envError = IllegalStateException().takeIf { status == CommandStatus.FAILED }
            debug.executedSteps.add(step(status, "env.png", error = envError).apply {
                command = MaestroCommand(defineVariablesCommand = DefineVariablesCommand(mapOf("NAME" to "test")))
            })
            debug.executedSteps.add(step(CommandStatus.FAILED, "leaf.png", 1, error))

            assertThat(debug.failureScreenshot(dir, dir)).isEqualTo("leaf.png")
        }
    }

    @Test
    fun `the same Flow on two shards links to each shard's own screenshot`() {
        val debug = FlowDebugOutput()
        debug.executedSteps.add(step(CommandStatus.FAILED, "failed.png"))
        val paths = (0..1).map { shard ->
            val flowDir = TestDebugReporter.createFlowDir(dir, "Checkout", shard)
            Files.createFile(flowDir.resolve("failed.png"))
            debug.failureScreenshot(flowDir, dir)
        }

        assertThat(paths).containsExactly("Checkout-shard-1/failed.png", "Checkout-shard-2/failed.png")
    }

    @Test
    fun `a missing screenshot never falls back to a diff or an earlier failure`() {
        val debug = FlowDebugOutput()
        debug.executedSteps.add(step(CommandStatus.FAILED, "first.png"))
        debug.executedSteps.add(step(CommandStatus.FAILED, "missing.png"))
        Files.createFile(dir.resolve("first.png"))
        Files.createFile(dir.resolve("diff.png"))

        assertThat(debug.failureScreenshot(dir, dir)).isNull()
        debug.executedSteps.last().artifacts.clear()
        assertThat(debug.failureScreenshot(dir, dir)).isNull()
    }

    private fun step(status: CommandStatus, path: String, depth: Int = 0, error: Throwable? = null) = CommandDebugMetadata(
        status = status,
        depth = depth,
        error = error,
        artifacts = mutableListOf(
            CommandArtifact(ArtifactKind.SCREENSHOT_DIFF, "diff.png"),
            CommandArtifact(ArtifactKind.SCREENSHOT, path),
        ),
    )
}
