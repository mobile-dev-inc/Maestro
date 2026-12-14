package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import maestro.cli.CliError
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/** Which version of Maestro flows are written for, as their workspace says it. See [WorkspaceVersion]. */
class WorkspaceVersionTest {

    @TempDir
    lateinit var temp: Path

    /** A repository, so that the search for a config ends here whatever is above the temp folder. */
    private val project get() = temp.resolve("project")

    @BeforeEach
    fun makeProject() {
        Files.createDirectories(project.resolve(".git"))
    }

    /** A folder of the project, with [config] as its `config.yaml` when it is given. */
    private fun folder(name: String, config: String? = null, configName: String = "config.yaml"): File {
        val folder = Files.createDirectories(project.resolve(name))
        if (config != null) Files.writeString(folder.resolve(configName), config)
        return folder.toFile()
    }

    private fun flow(folder: File, name: String = "login.yaml"): File =
        folder.resolve(name).also { Files.writeString(it.toPath(), "appId: com.example.app\n---\n- launchApp\n") }

    @Test
    fun `a workspace is Maestro 3 when its config says version 3`() {
        for (said in listOf("version: 3", "version: \"3\"", "version: 3.0", "version: '3.1'", "flows:\n  - '*'\nversion: 3\n")) {
            val workspace = folder("says-" + said.hashCode(), said)

            val found = WorkspaceVersion.of(listOf(workspace))

            assertThat(found.version).isEqualTo(3)
            assertThat(found.config).isEqualTo(workspace.resolve("config.yaml").toPath())
        }
    }

    @Test
    fun `a workspace that says anything else, or nothing, is Maestro 2`() {
        val configs = listOf("version: 2", "flows:\n  - '*'\n", "version: 4", "version: three", "version: 30", "", ": not: yaml: [", "- version: 3")
        for (said in configs) {
            val workspace = folder("says-" + said.hashCode(), said)

            assertThat(WorkspaceVersion.of(listOf(workspace)).version).isEqualTo(2)
        }
    }

    @Test
    fun `flows that belong to no workspace are Maestro 2`() {
        val flows = folder("flows")

        for (given in listOf(flows, flow(flows), flows.resolve("not-there.yaml"))) {
            val found = WorkspaceVersion.of(listOf(given))

            assertThat(found.version).isEqualTo(2)
            assertThat(found.config).isNull()
        }
        assertThat(WorkspaceVersion.of(emptyList()).version).isEqualTo(2)
    }

    @Test
    fun `a flow finds its workspace in the folders above it`() {
        val workspace = folder("workspace", "version: 3")
        val deep = folder("workspace/auth/two-factor")

        for (given in listOf(flow(workspace), deep, flow(deep), folder("workspace/auth"), deep.resolve("not-there.yaml"))) {
            val found = WorkspaceVersion.of(listOf(given))

            assertThat(found.version).isEqualTo(3)
            assertThat(found.config).isEqualTo(workspace.resolve("config.yaml").toPath())
        }
    }

    @Test
    fun `the nearest config decides`() {
        folder("workspace", "version: 3")
        val legacy = folder("workspace/legacy", "flows:\n  - '*'\n")
        val next = folder("old", "version: 2")
        val migrated = folder("old/migrated", "version: 3")

        assertThat(WorkspaceVersion.of(listOf(flow(legacy))).version).isEqualTo(2)
        assertThat(WorkspaceVersion.of(listOf(flow(next))).version).isEqualTo(2)
        assertThat(WorkspaceVersion.of(listOf(flow(migrated))).version).isEqualTo(3)
    }

    @Test
    fun `a config may be called config yml`() {
        val workspace = folder("workspace", "version: 3", configName = "config.yml")

        assertThat(WorkspaceVersion.of(listOf(flow(workspace))).version).isEqualTo(3)
    }

    @Test
    fun `a config outside the repository is not read`() {
        Files.writeString(temp.resolve("config.yaml"), "version: 3")
        val flows = folder("flows")

        assertThat(WorkspaceVersion.of(listOf(flow(flows))).version).isEqualTo(2)
        // The repository's own is, at its top.
        Files.writeString(project.resolve("config.yaml"), "version: 3")
        assertThat(WorkspaceVersion.of(listOf(flow(flows))).version).isEqualTo(3)
    }

    @Test
    fun `a config that is given decides for every flow`() {
        val maestro3 = folder("three", "version: 3")
        val maestro2 = folder("two")
        val given = folder("configs", "version: 3", configName = "ci.yaml").resolve("ci.yaml")
        val plain = folder("configs").resolve("plain.yaml").also { Files.writeString(it.toPath(), "flows:\n  - '*'\n") }

        assertThat(WorkspaceVersion.of(listOf(maestro2), given).version).isEqualTo(3)
        assertThat(WorkspaceVersion.of(listOf(maestro2, maestro3), given).version).isEqualTo(3)
        assertThat(WorkspaceVersion.of(listOf(maestro3), plain).version).isEqualTo(2)
        // One that is not there says nothing. The command that was given it says that it is missing.
        assertThat(WorkspaceVersion.of(listOf(maestro3), File(project.toFile(), "nowhere.yaml")).version).isEqualTo(2)
    }

    @Test
    fun `flows of different versions are not for one run`() {
        val maestro3 = folder("three", "version: 3")
        val maestro2 = folder("two")
        val alsoMaestro3 = folder("more", "version: 3")

        val error = assertThrows<CliError> { WorkspaceVersion.of(listOf(maestro2, maestro3)) }

        assertThat(error.message).isEqualTo(
            "These flows are written for different versions of Maestro, and one run takes one version:\n" +
                "  Maestro 3: $maestro3 (`version: 3` in ${maestro3.resolve("config.yaml")})\n" +
                "  Maestro 2: $maestro2\n" +
                "Run them separately."
        )
        // Workspaces of one version run together.
        assertThat(WorkspaceVersion.of(listOf(maestro3, alsoMaestro3)).version).isEqualTo(3)
    }
}
