package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.ClientProcess
import maestro.cli.analytics.PostHogStandIn
import maestro.cli.cloud.writeIosApp
import maestro.cli.engine.FakeEngineApi
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Which engine the client asks: the one the flows are written for, as their workspace says, and Maestro 3
 * for the commands that are named for it. Both engines are fake ones, and Maestro 3 is installed where the
 * client looks for it. See [ClientProcess].
 */
class EngineSwitchingTest : ClientProcess() {

    private val maestro3Dir get() = dir.resolve("state").resolve("maestro").resolve("engines").resolve("maestro-engine-3")
    private val requests3 get() = dir.resolve("requests.txt.3")

    private fun installMaestro3() {
        Files.createDirectories(maestro3Dir)
        Files.writeString(maestro3Dir.resolve("engine.properties"), "main-class=${FakeEngineApi::class.java.name}\njvm-args=-Dfake.engine=3\n")
        Files.copy(engineDir.resolve("fake-engine.jar"), maestro3Dir.resolve("fake-engine.jar"))
    }

    /** A workspace: its config, when it has one, and its flows in a folder below. Returns that folder. */
    private fun workspace(name: String, config: String?, vararg flows: String = arrayOf("login")): Path {
        val workspace = Files.createDirectories(dir.resolve(name))
        // A repository of its own, so that nothing above the test's folder is read.
        Files.createDirectories(workspace.resolve(".git"))
        if (config != null) Files.writeString(workspace.resolve("config.yaml"), config)
        val folder = Files.createDirectories(workspace.resolve("flows"))
        flows.forEach { Files.writeString(folder.resolve("$it.yaml"), "a flow") }
        return folder
    }

    private fun maestro(vararg arguments: String, stdin: String? = null): Exited =
        client(*arguments, stdin = stdin, environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()))

    /** The methods [engine] was asked for, in order: none when it was never started. */
    private fun asked(engine: Path): List<String> =
        if (!Files.exists(engine)) emptyList()
        else Files.readAllLines(engine).map { Regex("\"method\":\"([a-z_]+)\"").find(it)!!.groupValues[1] }

    @Test
    fun `flows of a workspace that says version 3 are run by Maestro 3`() {
        installMaestro3()
        val flows = workspace("three", "version: 3\n", "a", "b")

        val client = maestro("test", flows.toString())

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).contains("2/2 Flows Passed")
        assertThat(asked(requests3)).containsExactly("plan", "devices", "run", "run").inOrder()
        assertThat(asked(requests)).isEmpty()
    }

    @Test
    fun `a flow file finds its workspace in the folders above it`() {
        installMaestro3()
        val flows = workspace("three", "version: 3\n")
        val deep = Files.createDirectories(flows.resolve("auth").resolve("two-factor"))
        Files.writeString(deep.resolve("code.yaml"), "a flow")

        val client = maestro("--no-ansi", "test", deep.resolve("code.yaml").toString())

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(asked(requests3)).containsExactly("plan", "devices", "run").inOrder()
        assertThat(asked(requests)).isEmpty()
    }

    @Test
    fun `flows of a workspace that says nothing, or says 2, are run by Maestro 2`() {
        installMaestro3()
        val plain = workspace("plain", config = null)
        val two = workspace("two", "version: 2\n")

        assertThat(maestro("test", plain.toString(), two.toString()).exitCode).isEqualTo(0)

        assertThat(asked(requests)).containsExactly("plan", "devices", "run", "run").inOrder()
        assertThat(asked(requests3)).isEmpty()
    }

    @Test
    fun `a config that is given decides in place of the workspace's own`() {
        installMaestro3()
        val flows = workspace("plain", config = null)
        val config = Files.writeString(dir.resolve("ci.yaml"), "version: 3\n")

        assertThat(maestro("test", "--config", config.toString(), flows.toString()).exitCode).isEqualTo(0)

        assertThat(asked(requests3)).containsExactly("plan", "devices", "run").inOrder()
        assertThat(asked(requests)).isEmpty()
    }

    @Test
    fun `flows for Maestro 3 are not run where it is not installed, and the user is told where it would be`() {
        val flows = workspace("three", "version: 3\n")

        val client = maestro("test", flows.toString())

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim().replace("\r\n", "\n")).isEqualTo(
            "These flows are written for Maestro 3 (`version: 3` in ${flows.resolveSibling("config.yaml")}), and Maestro 3 is not installed.\n" +
                "Maestro looks for it in $maestro3Dir"
        )
        assertThat(asked(requests)).isEmpty()
    }

    @Test
    fun `flows of two versions are not run together`() {
        installMaestro3()
        val three = workspace("three", "version: 3\n")
        val two = workspace("two", config = null)

        val client = maestro("test", two.toString(), three.toString())

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(clientErrors()).contains("These flows are written for different versions of Maestro, and one run takes one version:")
        assertThat(clientErrors()).contains("  Maestro 3: $three (`version: 3` in ${three.resolveSibling("config.yaml")})")
        assertThat(clientErrors()).contains("  Maestro 2: $two")
        assertThat(asked(requests) + asked(requests3)).isEmpty()
    }

    @Test
    fun `what only Maestro 2 has is turned down for flows of Maestro 3, before an engine is started`() {
        installMaestro3()
        val three = workspace("three", "version: 3\n")
        val two = workspace("two", config = null)

        val refused = maestro("test", "--headless", three.toString())

        assertThat(refused.exitCode).isEqualTo(2)
        assertThat(clientErrors().trim()).isEqualTo("Option '--headless' is not available with Maestro 3.")
        assertThat(asked(requests) + asked(requests3)).isEmpty()

        // The same flows of Maestro 2 take it.
        assertThat(maestro("test", "--headless", two.toString()).exitCode).isEqualTo(0)
        assertThat(asked(requests)).containsExactly("plan", "devices", "run").inOrder()
    }

    @Test
    fun `check-syntax asks the engine the files are written for`() {
        installMaestro3()
        val three = workspace("three", "version: 3\n")
        val two = workspace("two", config = null)

        assertThat(maestro("check-syntax", three.resolve("login.yaml").toString()).exitCode).isEqualTo(0)
        assertThat(asked(requests3)).containsExactly("check_syntax")
        assertThat(asked(requests)).isEmpty()

        assertThat(maestro("check-syntax", two.resolve("login.yaml").toString()).exitCode).isEqualTo(0)
        assertThat(asked(requests)).containsExactly("check_syntax")
        assertThat(asked(requests3)).containsExactly("check_syntax")

        // A flow on stdin belongs to no workspace.
        assertThat(maestro("check-syntax", "-", stdin = "appId: com.example.app\n---\n- launchApp\n").exitCode).isEqualTo(0)
        assertThat(asked(requests)).containsExactly("check_syntax", "check_syntax")

        // The form of the report is Maestro 2's to choose.
        val refused = maestro("check-syntax", "--format", "json", three.resolve("login.yaml").toString())
        assertThat(refused.exitCode).isEqualTo(2)
        assertThat(clientErrors().trim()).isEqualTo("Option '--format' is not available with Maestro 3.")
    }

    @Test
    fun `record has the engine the flow is written for run it and record the screen`() {
        installMaestro3()
        val three = workspace("three", "version: 3\n")

        // The fake engine records nothing, which ends the command. What matters here is who was asked.
        maestro("--no-ansi", "record", three.resolve("login.yaml").toString())

        assertThat(asked(requests3)).containsExactly("plan", "devices", "run").inOrder()
        assertThat(Files.readAllLines(requests3).last()).contains("\"recording\":")
        assertThat(asked(requests)).isEmpty()
    }

    @Test
    fun `cloud asks the engine the flows are written for about them, and uploads them`() {
        installMaestro3()
        val three = workspace("three", "version: 3\n")
        val two = workspace("two", config = null)
        writeIosApp(dir.resolve("app.zip"))

        PostHogStandIn().use { cloud ->
            fun upload(flows: Path) = client(
                "cloud", "--api-url", cloud.url, "--api-key", "the-key", "--project-id", "proj_1", "--async", "app.zip", flows.toString(),
                postHog = cloud,
                environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString(), "MAESTRO_API_URL" to cloud.url),
            )

            val client = upload(three)

            assertWithMessage(Files.readString(stdout) + clientErrors()).that(client.exitCode).isEqualTo(0)
            assertThat(asked(requests3)).containsExactly("plan", "plan").inOrder()
            assertThat(asked(requests)).isEmpty()
            assertThat(cloud.uploads()).hasSize(1)

            assertThat(upload(two).exitCode).isEqualTo(0)
            assertThat(asked(requests)).containsExactly("plan", "plan").inOrder()
            assertThat(asked(requests3)).hasSize(2)
            assertThat(cloud.uploads()).hasSize(2)
        }
    }

    @Test
    fun `hierarchy3 prints the screen as Maestro 3 reads it, and hierarchy as Maestro 2 does`() {
        installMaestro3()

        val three = maestro("hierarchy3")

        assertWithMessage(clientErrors()).that(three.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo("""{"elements":[],"engine":3}""")
        assertThat(asked(requests3)).containsExactly("devices", "hierarchy").inOrder()
        assertThat(Files.readAllLines(requests3).last()).contains("\"params\":{\"device\":\"fake-1\"}")
        // Maestro 2 would start a device, and there is one up.
        assertThat(asked(requests)).isEmpty()

        assertThat(maestro("hierarchy").exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo("""{"elements":[]}""")
        assertThat(asked(requests)).containsExactly("devices", "hierarchy").inOrder()
        assertThat(asked(requests3)).hasSize(2)

        // The device the user names is the one that is asked about.
        assertThat(maestro("--device", "fake-2", "hierarchy3").exitCode).isEqualTo(0)
        assertThat(Files.readAllLines(requests3).last()).contains("\"params\":{\"device\":\"fake-2\"}")
    }

    @Test
    fun `hierarchy3 says what is missing where Maestro 3 is not installed, and the help does not list it`() {
        val client = maestro("hierarchy3")

        assertThat(client.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim().replace("\r\n", "\n")).isEqualTo(
            "`maestro hierarchy3` reads the screen with Maestro 3, and Maestro 3 is not installed.\nMaestro looks for it in $maestro3Dir"
        )
        assertThat(asked(requests)).isEmpty()

        maestro("--help")
        assertThat(Files.readString(stdout)).doesNotContain("hierarchy3")
        installMaestro3()
        maestro("--help")
        assertThat(Files.readString(stdout)).contains("hierarchy3")
    }
}
