package maestro.cli.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

class WorkspaceRootTest {

    @TempDir
    lateinit var temp: Path

    private lateinit var cwd: Path

    @BeforeEach
    fun setUp() {
        cwd = Files.createDirectories(temp.resolve("project"))
    }

    private fun file(path: String): Path {
        val file = temp.resolve(path)
        Files.createDirectories(file.parent)
        return Files.writeString(file, "appId: com.example\n---\n- launchApp\n")
    }

    private fun folder(path: String): Path = Files.createDirectories(temp.resolve(path))

    @Test
    fun `a folder is its own root, also when a folder above it has a config`() {
        file("project/config.yaml")
        val flows = folder("project/flows")

        assertThat(WorkspaceRoot.of(listOf(flows), cwd)).isEqualTo(flows)
    }

    @Test
    fun `a file's root is the nearest folder above it with a config`() {
        file("project/config.yaml")
        file("project/flows/config.yaml")
        val flow = file("project/flows/login/flow.yaml")

        assertThat(WorkspaceRoot.of(listOf(flow), cwd)).isEqualTo(temp.resolve("project/flows"))
    }

    @Test
    fun `a config named config yml marks a root too`() {
        file("project/flows/config.yml")
        val flow = file("project/flows/login/flow.yaml")

        assertThat(WorkspaceRoot.of(listOf(flow), cwd)).isEqualTo(temp.resolve("project/flows"))
    }

    @Test
    fun `a file with no config above it has the working directory as root when it is inside it`() {
        val flow = file("project/flows/login/flow.yaml")

        assertThat(WorkspaceRoot.of(listOf(flow), cwd)).isEqualTo(cwd)
    }

    @Test
    fun `a file with no config above it and outside the working directory has its own folder as root`() {
        val flow = file("elsewhere/flows/flow.yaml")

        assertThat(WorkspaceRoot.of(listOf(flow), cwd)).isEqualTo(temp.resolve("elsewhere/flows"))
    }

    @Test
    fun `several paths follow the same steps from the folder that contains them all`() {
        file("project/flows/config.yaml")
        val login = file("project/flows/login/flow.yaml")
        val checkout = folder("project/flows/checkout/cart")

        assertThat(WorkspaceRoot.of(listOf(login, checkout), cwd)).isEqualTo(temp.resolve("project/flows"))
    }

    @Test
    fun `several paths with no config above them have the working directory as root when they are inside it`() {
        val login = file("project/a/login.yaml")
        val checkout = file("project/b/checkout.yaml")

        assertThat(WorkspaceRoot.of(listOf(login, checkout), cwd)).isEqualTo(cwd)
    }

    @Test
    fun `several paths outside the working directory have the folder that contains them all as root`() {
        val login = file("elsewhere/a/login.yaml")
        val checkout = folder("elsewhere/b")

        assertThat(WorkspaceRoot.of(listOf(login, checkout), cwd)).isEqualTo(temp.resolve("elsewhere"))
    }

    @Test
    fun `dots are taken out of a path`() {
        val flows = folder("project/flows")

        assertThat(WorkspaceRoot.of(listOf(flows.resolve("../flows/.")), cwd)).isEqualTo(flows)
    }

    @Test
    fun `a relative path is read from where the process runs`() {
        // The process runs in the module's folder, which holds this file and no config.
        val relative = Paths.get("src/test/kotlin/maestro/cli/util/WorkspaceRootTest.kt")
        val processDirectory = Paths.get("").toAbsolutePath()

        assertThat(WorkspaceRoot.of(listOf(relative), processDirectory)).isEqualTo(processDirectory)
    }

    @Test
    fun `a file reached through a link to the working directory has the working directory as root, spelled as the file is`() {
        // Given: the working directory is known by where it really is, and the file is named through a link to it.
        val flow = file("project/flows/login/flow.yaml")
        val link = Files.createSymbolicLink(temp.resolve("link-to-project"), cwd)
        val throughLink = link.resolve("flows/login/flow.yaml")

        // When
        val root = WorkspaceRoot.of(listOf(throughLink), cwd.toRealPath())

        // Then
        assertThat(root).isEqualTo(link)
        assertThat(throughLink.startsWith(root)).isTrue()
        assertThat(Files.isSameFile(root, cwd)).isTrue()
        assertThat(Files.isSameFile(throughLink, flow)).isTrue()
    }

    @Test
    fun `a working directory spelled through a link is still the root of a file spelled by where it really is`() {
        val flow = file("project/flows/login/flow.yaml").toRealPath()
        val link = Files.createSymbolicLink(temp.resolve("link-to-project"), cwd)

        assertThat(WorkspaceRoot.of(listOf(flow), link)).isEqualTo(cwd.toRealPath())
    }

    @Test
    fun `several files reached through a link have the working directory as root`() {
        file("project/a/login.yaml")
        file("project/b/checkout.yaml")
        val link = Files.createSymbolicLink(temp.resolve("link-to-project"), cwd)

        val root = WorkspaceRoot.of(listOf(link.resolve("a/login.yaml"), link.resolve("b/checkout.yaml")), cwd.toRealPath())

        assertThat(root).isEqualTo(link)
    }

    @Test
    fun `a folder that is only inside the working directory through a link is its own root`() {
        // Given: a folder elsewhere that a link inside the working directory points to.
        val flow = file("elsewhere/flows/flow.yaml")
        Files.createSymbolicLink(cwd.resolve("linked-flows"), flow.parent)

        // When the file is named by where it really is
        val root = WorkspaceRoot.of(listOf(flow), cwd)

        // Then
        assertThat(root).isEqualTo(flow.parent)
    }

    @Test
    fun `a file named through a link inside the working directory has the working directory as root`() {
        val flow = file("elsewhere/flows/flow.yaml")
        val link = Files.createSymbolicLink(cwd.resolve("linked-flows"), flow.parent)

        assertThat(WorkspaceRoot.of(listOf(link.resolve("flow.yaml")), cwd)).isEqualTo(cwd)
    }

    @Test
    fun `the config that applies is the one of the first folder given that has one`() {
        val first = folder("project/first")
        val second = file("project/second/config.yaml").parent
        val third = file("project/third/config.yml").parent

        assertThat(WorkspaceRoot.configFileIn(listOf(first, second, third))).isEqualTo(second.resolve("config.yaml"))
        assertThat(WorkspaceRoot.configFileIn(listOf(third, second))).isEqualTo(third.resolve("config.yml"))
    }

    @Test
    fun `no config applies to a run of files, also when one sits beside a config`() {
        file("project/flows/config.yaml")
        val flow = file("project/flows/flow.yaml")

        assertThat(WorkspaceRoot.configFileIn(listOf(flow))).isNull()
        assertThat(WorkspaceRoot.configFileIn(listOf(folder("project/empty")))).isNull()
    }
}
