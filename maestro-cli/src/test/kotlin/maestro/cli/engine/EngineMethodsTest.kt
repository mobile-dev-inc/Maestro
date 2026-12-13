package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** What the client makes of an engine's methods, and what it sends them, with [FakeEngineApi] as the engine. */
class EngineMethodsTest {

    @TempDir
    lateinit var dir: Path

    private val engines by lazy { FakeEngines(dir.resolve("engine").also { Files.createDirectories(it) }) }
    private val api by lazy { engines.api() }

    @AfterEach
    fun close() = engines.close()

    private fun flows(folder: String, vararg names: String): Path {
        val flows = Files.createDirectories(dir.resolve(folder))
        names.forEach { Files.writeString(flows.resolve(it), "appId: com.example.app\n---\n- launchApp\n") }
        return flows
    }

    @Test
    fun `a plan says what each flow goes by and declares`() {
        val folder = flows("flows", "login.yaml", "tagged.yaml")

        val plan = FlowPlan.ask(api, FlowPlan.Request(flows = listOf(folder.toFile())))

        val (login, tagged) = plan.flows
        assertThat(login.name).isEqualTo("LOGIN")
        assertThat(login.tags).isEmpty()
        assertThat(login.properties).isEmpty()
        assertThat(tagged.name).isEqualTo("TAGGED")
        assertThat(tagged.tags).containsExactly("smoke")
        assertThat(tagged.properties).containsExactly("owner", "accounts")
        // Nothing asked of the run by the workspace.
        assertThat(plan.outputDir).isNull()
        assertThat(plan.options).isEmpty()
        assertThat(plan.groups.single().ordered).isFalse()
    }

    @Test
    fun `a plan says what the workspace asks of a run, and which flows have to run in order`() {
        val configured = FlowPlan.ask(api, FlowPlan.Request(flows = listOf(flows("configured-flows", "login.yaml").toFile())))
        val partlyOrdered = FlowPlan.ask(
            api,
            FlowPlan.Request(flows = listOf(flows("partly-ordered-flows", "first-a.yaml", "first-b.yaml", "later.yaml").toFile())),
        )

        assertThat(configured.outputDir).isEqualTo("results")
        assertThat(configured.options.toString()).isEqualTo("""{"from_plan":true}""")
        val (first, rest) = partlyOrdered.groups
        assertThat(first.ordered).isTrue()
        assertThat(first.stopOnFailure).isTrue()
        assertThat(first.flows.map { it.name }).containsExactly("FIRST-A", "FIRST-B").inOrder()
        assertThat(rest.ordered).isFalse()
        assertThat(rest.flows.map { it.name }).containsExactly("LATER")
    }

    @Test
    fun `several paths are planned as one selection`() {
        val one = flows("some", "a.yaml").resolve("a.yaml")
        val other = flows("more", "b.yaml", "c.yaml")

        val plan = FlowPlan.ask(api, FlowPlan.Request(flows = listOf(one.toFile(), other.toFile())))

        assertThat(plan.flows.map { it.name }).containsExactly("A", "B", "C").inOrder()
    }

    @Test
    fun `a run is given a folder for its files and the engine's own options`() {
        val flow = flows("flows", "login.yaml").resolve("login.yaml")
        val artifacts = dir.resolve("out").resolve("login")

        val run = FlowRun.run(
            api,
            FlowRun.Request(
                device = "fake-1",
                flow = flow.toFile(),
                env = mapOf("USER" to "ada"),
                artifacts = artifacts,
                options = buildJsonObject { put("reinstall_driver", false) },
            ),
        )

        assertThat(run.passed).isTrue()
        assertThat(run.error).isNull()
        val sent = engines.requests("run").single()
        assertThat(sent).contains(""""env":{"USER":"ada"}""")
        assertThat(sent).contains("\"artifacts\":" + quoted(artifacts.toAbsolutePath().toString()))
        assertThat(sent).contains(""""options":{"reinstall_driver":false}""")
    }

    @Test
    fun `a run without a folder or options asks for neither`() {
        FlowRun.run(api, FlowRun.Request(device = "fake-1", yaml = "- back"))

        assertThat(engines.requests("run").single()).endsWith(""""params":{"device":"fake-1","yaml":"- back","env":{}}}""")
    }

    @Test
    fun `a flow that failed says where, and what may help`() {
        val failed = FlowRun.run(api, FlowRun.Request(device = "fake-1", yaml = "failing")).error!!

        assertThat(failed.message).isEqualTo("Element not found: Search")
        assertThat(failed.command).isEqualTo("2")
        assertThat(failed.hint).isEqualTo("Nothing on the screen reads Search")
        assertThat(failed.detail).isNull()
    }

    @Test
    fun `a flow that could not be read says so as a terminal shows it`() {
        val failed = FlowRun.run(api, FlowRun.Request(device = "fake-1", yaml = "unreadable")).error!!

        assertThat(failed.message).isEqualTo("Config Section Required")
        assertThat(failed.command).isNull()
        assertThat(failed.hint).isNull()
        assertThat(failed.detail).isEqualTo("> Config Section Required\n\n  A flow starts with its configuration")
    }

    @Test
    fun `the devices are asked for with the engine's own options, when there are some`() {
        val plain = EngineDevice.list(api)
        val elsewhere = EngineDevice.list(api, buildJsonObject { put("host", "10.0.0.7"); put("port", 5037) })

        assertThat(plain.map { it.id }).isEqualTo(elsewhere.map { it.id })
        assertThat(plain.filter { it.connected }.map { it.name }).containsExactly("Fake Phone")
        val (first, second) = engines.requests("devices")
        assertThat(first).endsWith(""""method":"devices","params":{}}""")
        assertThat(second).endsWith(""""params":{"options":{"host":"10.0.0.7","port":5037}}}""")
    }

    private fun quoted(text: String) = "\"" + text.replace("\\", "\\\\") + "\""
}
