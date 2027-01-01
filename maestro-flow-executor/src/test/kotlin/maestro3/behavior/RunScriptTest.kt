package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.AppId
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Skipped
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_API_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.SCRIPT_UPLOAD_REFUSED
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * `runScript`, the `output` object scripts share, what a script is given to read, and where a file a script
 * uploads is looked for.
 */
class RunScriptTest {

    @Test
    fun `runScript sets output that a later command reads`() {
        val flow = """
            appId: com.example
            ---
            - runScript: set.js
            - inputText: ${'$'}{output.name}
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("set.js" to """output.name = "Ann""""))

        assertThat(device.steps).containsExactly(InputTextStep("Ann"))
        assertThat(execution.steps).containsExactly(
            StepSummary("runScript set.js", Passed),
            StepSummary("""inputText "Ann"""", Passed),
        ).inOrder()
    }

    @Test
    fun `output is shared by the whole execution, subflows included`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - inputText: ${'$'}{output.name}
        """
        val files = mapOf(
            "sub.yaml" to "- runScript: set.js",
            "set.js" to """output.name = "Ann"""",
        )
        val device = FakeDevice()

        execute(flow, device, files)

        assertThat(device.steps).containsExactly(InputTextStep("Ann"))
    }

    @Test
    fun `runScript env is visible to the script only`() {
        val flow = """
            appId: com.example
            ---
            - runScript:
                file: set.js
                env:
                  WHO: Bo
            - inputText: ${'$'}{output.name}
            - inputText: ${'$'}{WHO || "gone"}
        """
        val device = FakeDevice()

        execute(flow, device, files = mapOf("set.js" to "output.name = WHO"))

        assertThat(device.steps).containsExactly(InputTextStep("Bo"), InputTextStep("gone")).inOrder()
    }

    @Test
    fun `what a script prints arrives on the step's consoleOutput`() {
        val flow = """
            appId: com.example
            ---
            - runScript: print.js
        """
        val script = """
            console.log("a");
            console.log("b");
        """

        val execution = execute(flow, files = mapOf("print.js" to script))

        assertThat(execution.events.filterIsInstance<StepFinished>().map { it.consoleOutput }).containsExactly(listOf("a", "b"))
    }

    /** A step's script is any script the step ran: one written in a value of a device command counts. */
    @Test
    fun `what a script in a value prints arrives on that step's consoleOutput`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{console.log("typing"), "hello"}
            - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(device.steps.firstOrNull()).isEqualTo(InputTextStep("hello"))
        assertThat(execution.events.filterIsInstance<StepFinished>().map { it.consoleOutput })
            .containsExactly(listOf("typing"), emptyList<String>()).inOrder()
    }

    @Test
    fun `a script that throws fails the step as script_threw`() {
        val flow = """
            appId: com.example
            ---
            - runScript: boom.js
        """

        val execution = execute(flow, files = mapOf("boom.js" to """throw new Error("no")"""))

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runScript")
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to SCRIPT_THREW)
        assertThat(execution.failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `runScript with a false condition is skipped`() {
        val flow = """
            appId: com.example
            ---
            - runScript:
                file: set.js
                when:
                  true: ${'$'}{false}
            - inputText: ${'$'}{output.name || "untouched"}
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("set.js" to """output.name = "Ann""""))

        val names = execution.events.filterIsInstance<StepStarted>().map { it.name }
        assertThat(names).containsExactly("runScript", "inputText").inOrder()
        assertThat(execution.steps.map { it.outcome }).containsExactly(Skipped, Passed).inOrder()
        assertThat(device.steps).containsExactly(InputTextStep("untouched"))
    }

    @Test
    fun `the flow's app id is evaluated once, at flow start`() {
        val flow = """
            appId: ${'$'}{output.app || "com.first"}
            ---
            - runScript: set.js
            - launchApp
        """
        val device = FakeDevice()

        val execution = execute(flow, device, files = mapOf("set.js" to """output.app = "com.second""""))

        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.first")))
        assertThat(execution.events.filterIsInstance<FlowStarted>().map { it.appId }).containsExactly("com.first")
        assertThat(execution.steps.map { it.outcome }).containsExactly(Passed, Passed).inOrder()
    }

    @Test
    fun `maestro platform is the device's platform`() {
        val flow = """
            appId: com.example
            ---
            - runScript: platform.js
            - inputText: ${'$'}{output.p}
        """
        val device = FakeDevice()
        device.platform = DevicePlatform.Ios

        execute(flow, device, files = mapOf("platform.js" to "output.p = maestro.platform"))

        assertThat(device.steps).containsExactly(InputTextStep("ios"))
    }

    @Test
    fun `maestro copiedText is there and null until something is copied`() {
        // An undeclared member would be undefined, and `undefined === null` is false.
        val flow = """
            appId: com.example
            ---
            - runFlow:
                when:
                  true: ${'$'}{maestro.copiedText === null}
                commands:
                  - tapOn: A
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(TapOnStep(element(text = "A")))
        assertThat(execution.steps.map { it.outcome }).containsExactly(Passed, Passed).inOrder()
    }

    @Test
    fun `faker is not built yet and says so`() {
        val flow = """
            appId: com.example
            ---
            - runScript: fake.js
        """

        val execution = execute(flow, files = mapOf("fake.js" to "output.n = faker.name().firstName()"))

        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to SCRIPT_API_NOT_BUILT)
        assertThat(execution.failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(execution.failure?.message).contains("faker")
        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
    }

    @Test
    fun `a script's upload resolves from the script's folder`() {
        val flow = """
            appId: com.example
            ---
            - runScript: scripts/up.js
            - inputText: ${'$'}{output.status}
        """
        val files = mapOf(
            "scripts/up.js" to """output.status = http.post(URL, {multipartForm: {data: {filePath: "data.txt"}}}).status""",
            "scripts/data.txt" to "beside the script",
            "data.txt" to "beside the flow",
        )
        val device = FakeDevice()

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200))

            execute(flow, device, files, env = mapOf("URL" to server.url("/upload").toString()))

            assertThat(device.steps).containsExactly(InputTextStep("200"))
            assertThat(server.requestCount).isEqualTo(1)
            val sent = server.takeRequest(1, TimeUnit.SECONDS)?.body?.readUtf8()
            assertThat(sent).contains("beside the script")
            assertThat(sent).doesNotContain("beside the flow")
        }
    }

    @Test
    fun `an inline script's upload resolves from the flow's folder`() {
        val flow = """
            appId: com.example
            ---
            - inputText: '${'$'}{http.post(URL, {multipartForm: {data: {filePath: "data.txt"}}}).status}'
        """
        val device = FakeDevice()

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200))

            execute(flow, device, files = mapOf("data.txt" to "beside the flow"), env = mapOf("URL" to server.url("/upload").toString()))

            assertThat(device.steps).containsExactly(InputTextStep("200"))
            assertThat(server.requestCount).isEqualTo(1)
            assertThat(server.takeRequest(1, TimeUnit.SECONDS)?.body?.readUtf8()).contains("beside the flow")
        }
    }

    @Test
    fun `an inline script's upload inside a subflow resolves from the subflow's folder`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub/flow.yaml
        """
        val files = mapOf(
            "sub/flow.yaml" to """- inputText: '${'$'}{http.post(URL, {multipartForm: {data: {filePath: "data.txt"}}}).status}'""",
            "sub/data.txt" to "beside the subflow",
        )
        val device = FakeDevice()

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200))

            execute(flow, device, files, env = mapOf("URL" to server.url("/upload").toString()))

            assertThat(device.steps).containsExactly(InputTextStep("200"))
            assertThat(server.requestCount).isEqualTo(1)
            assertThat(server.takeRequest(1, TimeUnit.SECONDS)?.body?.readUtf8()).contains("beside the subflow")
        }
    }

    /**
     * An upload that was broken for any reason would pass the second half, so the first half sends one: the same
     * script, through a link that points at a file inside the workspace.
     */
    @Test
    fun `an upload through a link that points outside the workspace fails the script`() {
        val flow = """
            appId: com.example
            ---
            - runScript: scripts/up.js
        """
        val files = mapOf(
            "scripts/up.js" to """output.status = http.post(URL, {multipartForm: {data: {filePath: "linked.txt"}}}).status""",
            "data/inside.txt" to "inside the workspace",
        )

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200))
            val env = mapOf("URL" to server.url("/upload").toString())

            val toInside = mapOf("scripts/linked.txt" to Path.of("../data/inside.txt"))

            val inside = execute(flow, files = files, env = env, links = toInside)
            val execution = inWorkspace(mapOf("secret.txt" to "outside the workspace")) { outside ->
                execute(flow, files = files, env = env, links = mapOf("scripts/linked.txt" to outside.resolve("secret.txt")))
            }

            assertThat(inside.steps.map { it.outcome }).containsExactly(Passed)
            assertThat(server.takeRequest(1, TimeUnit.SECONDS)?.body?.readUtf8()).contains("inside the workspace")
            assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("runScript")
            assertThat(execution.steps.map { it.outcome }).containsExactly(Failed)
            val uploadFailure = execution.events.filterIsInstance<StepFinished>().map { it.failure }.single()
            assertThat(uploadFailure).isInstanceOf(ScriptFailed::class.java)
            assertThat(uploadFailure?.code).isEqualTo(SCRIPT_UPLOAD_REFUSED)
            assertThat(execution.verdict).isEqualTo(Verdict.Failed)
            assertThat(server.requestCount).isEqualTo(1)
        }
    }

    /**
     * `..` is not what is refused: `../data.txt` climbs out of the script's folder, stays in the workspace and is
     * sent. The path that climbs out of the workspace is the one that fails.
     */
    @Test
    fun `an upload by a path that climbs out of the workspace fails the script`() {
        val flow = """
            appId: com.example
            ---
            - runScript: scripts/up.js
        """
        val upload = """output.status = http.post(URL, {multipartForm: {data: {filePath: "%s"}}}).status"""

        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200))
            server.enqueue(MockResponse().setResponseCode(200))
            val env = mapOf("URL" to server.url("/upload").toString())

            val staysInside =
                mapOf("scripts/up.js" to upload.format("../data.txt"), "data.txt" to "inside the workspace")

            val inside = execute(flow, files = staysInside, env = env)
            val execution = inWorkspace(mapOf("secret.txt" to "outside the workspace")) { outside ->
                execute(flow, files = mapOf("scripts/up.js" to upload.format("../../${outside.fileName}/secret.txt")), env = env)
            }

            assertThat(inside.steps.map { it.outcome }).containsExactly(Passed)
            assertThat(server.takeRequest(1, TimeUnit.SECONDS)?.body?.readUtf8()).contains("inside the workspace")
            assertThat(execution.steps.map { it.outcome }).containsExactly(Failed)
            val uploadFailure = execution.events.filterIsInstance<StepFinished>().map { it.failure }.single()
            assertThat(uploadFailure).isInstanceOf(ScriptFailed::class.java)
            assertThat(uploadFailure?.code).isEqualTo(SCRIPT_UPLOAD_REFUSED)
            assertThat(execution.verdict).isEqualTo(Verdict.Failed)
            assertThat(server.requestCount).isEqualTo(1)
        }
    }
}
