package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.ClientProcess
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * `maestro hierarchy`, which the client runs itself: it chooses the device, and prints what the engine answers.
 * The engine is a fake one. See [ClientProcess].
 */
class PrintHierarchyCommandTest : ClientProcess() {

    private fun hierarchy(vararg arguments: String, up: String? = null): Exited =
        client(
            *arguments,
            environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()) + listOfNotNull(up?.let { "FAKE_ENGINE_UP" to it }),
        )

    private fun asked(): String = Files.readAllLines(requests).single { "\"method\":\"hierarchy\"" in it }

    @Test
    fun `prints the screen of the device that is up, as the engine words it`() {
        val client = hierarchy("hierarchy")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo("""{"elements":[]}""")
        assertThat(clientErrors()).isEmpty()
        assertThat(engineAsked()).containsExactly("devices", "hierarchy").inOrder()
        assertThat(asked()).contains(""""params":{"device":"fake-1","options":{"format":"tree","reinstall_driver":true}}""")
        // The engine keeps its log in a folder of its own, where the runs of flows keep theirs.
        val logs = Files.list(dir.resolve("state").resolve("maestro").resolve("tests")).use { it.toList() }.single()
        assertThat(engineStarted().arguments).containsExactly("--logs", logs.toString()).inOrder()
    }

    @Test
    fun `what the user asks for goes to the engine, by the names it has for it`() {
        val client = hierarchy(
            "--device", "fake-2", "--platform", "android", "--host", "10.0.0.2", "--port", "5038", "--driver-host-port", "7100", "--verbose",
            "hierarchy", "--compact", "--no-reinstall-driver", "--android-webview-hierarchy", "devtools", "--apple-team-id", "TEAM",
        )

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).isEqualTo("element_num,depth,attributes,parent_num\n0,0,\"\",\n")
        // The device is the user's to name: the engine is not asked which there are.
        assertThat(engineAsked()).containsExactly("hierarchy")
        assertThat(asked()).contains(
            """"params":{"device":"fake-2","options":{"host":"10.0.0.2","port":5038,"format":"csv","reinstall_driver":false,""" +
                """"android_webview_hierarchy":"devtools","apple_team_id":"TEAM","driver_host_port":7100,"platform":"android"}}"""
        )
        assertThat(engineStarted().arguments.last()).isEqualTo("--verbose")
    }

    @Test
    fun `with more than one device up, the user has to say which`() {
        val both = hierarchy("hierarchy", up = "fake-1,fake-5")
        assertThat(both.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim())
            .isEqualTo("Multiple devices connected. Please specify a device using --device <id>. You can also narrow by platform using --platform <android|ios>.")
        assertThat(engineAsked()).containsExactly("devices")

        // The platform says which, where it leaves one.
        Files.delete(requests)
        val iPhone = hierarchy("--platform", "ios", "hierarchy", up = "fake-1,fake-5")
        assertWithMessage(clientErrors()).that(iPhone.exitCode).isEqualTo(0)
        assertThat(asked()).contains(""""device":"fake-5"""")

        Files.delete(requests)
        val twoPhones = hierarchy("--platform", "Android", "hierarchy", up = "fake-1,fake-2")
        assertThat(twoPhones.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("Multiple devices connected. Please specify a device using --device <id>.")

        // Or its place among the devices, in the order the engine finds them.
        Files.delete(requests)
        val second = hierarchy("hierarchy", "--device-index", "1", "--compact", up = "fake-1,fake-2")
        assertWithMessage(clientErrors()).that(second.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).startsWith("Running on Fake Phone" + System.lineSeparator() + "element_num,")
        assertThat(asked()).contains(""""device":"fake-1"""")
    }

    @Test
    fun `with no device up, or none that the engine knows, it says so`() {
        val none = hierarchy("hierarchy", up = "nothing")
        assertThat(none.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim())
            .isEqualTo("No running devices found. Please either start a device manually or via running maestro start-device, and try again.")
        assertThat(Files.readString(stdout).trim()).isEmpty()

        val unknown = hierarchy("--device", "missing", "hierarchy")
        assertThat(unknown.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("Device with id missing is not connected")

        val platform = hierarchy("--platform", "windows", "hierarchy")
        assertThat(platform.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("Unknown platform: 'windows'. Must be one of: Android, iOS, Web")
    }

    @Test
    fun `a browser is asked for by its platform, and is opened by the engine`() {
        val client = hierarchy("--platform", "web", "hierarchy")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(engineAsked()).containsExactly("hierarchy")
        assertThat(asked()).contains(""""device":"chromium"""")
    }
}
