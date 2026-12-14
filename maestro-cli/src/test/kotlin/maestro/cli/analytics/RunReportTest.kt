package maestro.cli.analytics

import com.google.common.truth.Truth.assertThat
import maestro.cli.command.maestroCommandLine
import maestro.cli.engine.Engine
import maestro.cli.engine.Engines
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RunReportTest {

    @TempDir
    lateinit var dir: Path

    private lateinit var flow: String
    private lateinit var folder: String

    @BeforeEach
    fun makeFlows() {
        flow = Files.createFile(dir.resolve("flow.yaml")).toString()
        folder = Files.createDirectory(dir.resolve("flows")).toString()
    }

    /** The report of the run that [args] ask for, as the client makes it once it has parsed them. */
    private fun reportOf(vararg args: String): RunReport? {
        val maestro = maestroCommandLine(Engines(Engine(Engine.MAESTRO_2, classpath = "", mainClass = "", jvmArgs = emptyList())))
        return RunReport.of(maestro.parseArgs(*args).asCommandLineList().last().getCommand())
    }

    @Test
    fun `a test of one flow file is a test run`() {
        for (args in listOf(
            arrayOf("test", flow),
            arrayOf("--device", "emulator-5554", "test", "-e", "A=b", flow),
            // One shard is no sharding.
            arrayOf("test", "--shard-all", "1", flow),
        )) {
            val report = reportOf(*args)!!

            assertThat(report.started).isEqualTo(TestRunStartedEvent())
            assertThat(report.finished(RunStatus.SUCCESS, 1200)).isEqualTo(TestRunFinishedEvent(status = RunStatus.SUCCESS, durationMs = 1200))
        }
    }

    @Test
    fun `a test of more than one flow, or with a report, is a workspace run`() {
        for (args in listOf(
            arrayOf("test", folder),
            arrayOf("test", flow, dir.resolve("other.yaml").toString()),
            arrayOf("test", "--format", "junit", flow),
            arrayOf("test", "--shard-all", "2", flow),
        )) {
            val report = reportOf(*args)!!

            assertThat(report.started).isEqualTo(WorkspaceRunStartedEvent())
            assertThat(report.finished(RunStatus.ERROR, 5)).isEqualTo(WorkspaceRunFinishedEvent(status = RunStatus.ERROR, durationMs = 5))
        }
    }

    @Test
    fun `a recording and a hierarchy are reported`() {
        val record = reportOf("--platform", "ios", "record", flow)!!
        assertThat(record.started).isEqualTo(RecordStartedEvent())
        assertThat(record.finished(RunStatus.SUCCESS, 9)).isEqualTo(RecordFinishedEvent(status = RunStatus.SUCCESS, durationMs = 9))

        val hierarchy = reportOf("hierarchy")!!
        assertThat(hierarchy.started).isEqualTo(PrintHierarchyStartedEvent())
        assertThat(hierarchy.finished(RunStatus.SUCCESS, 9)).isEqualTo(PrintHierarchyFinishedEvent(success = true, durationMs = 9))
        assertThat(hierarchy.finished(RunStatus.ERROR, 9)).isEqualTo(PrintHierarchyFinishedEvent(success = false, durationMs = 9))
    }

    @Test
    fun `other commands have no report of their run`() {
        assertThat(reportOf("cloud", "app.apk", "flows")).isNull()
        assertThat(reportOf("login")).isNull()
        assertThat(reportOf("mcp")).isNull()
    }
}
