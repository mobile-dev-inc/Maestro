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

    private fun hierarchy(vararg arguments: String, up: String? = null, stdin: String? = null): Exited =
        client(
            *arguments,
            stdin = stdin,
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
    fun `with no device up, the user is offered one to start, and with nobody there to choose it says what to do`() {
        val nobody = hierarchy("hierarchy", up = "nothing", stdin = "")

        assertThat(nobody.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim())
            .isEqualTo("Please either start a device manually or via running maestro start-device to proceed running your flows")
        assertThat(Files.readString(stdout).lines().filter { it.isNotBlank() }).containsExactly(
            "No running devices found. Launch a device manually or select a number from the options below:",
            "[1] Start or create a Maestro recommended device",
            "[2] List existing devices",
            "[3] Quit",
        ).inOrder()
        assertThat(engineAsked()).containsExactly("devices")
    }

    @Test
    fun `a device the user chooses among those that are not up is started, and is the one asked about`() {
        // The second of the choices, then a number there is no device for, then the third device.
        val client = hierarchy("--driver-host-port", "7100", "hierarchy", "--compact", up = "nothing", stdin = "2\n0\n3\n")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout).lines().filter { it.isNotBlank() }.drop(4).map { it.removePrefix("\u001b[H\u001b[2J") }).containsExactly(
            // The devices the engine could start, by platform. A browser is none of them.
            "Android",
            "[1] Fake Tablet",
            "[2] Fake Phone",
            "[3] Fake Phone, newer",
            "[4] Fake Phone, unknown",
            "Choose a device to boot and run on.",
            "Enter a number from the list above:",
            "Enter a number from the list above:",
            "Launching Android emulator...",
            "element_num,depth,attributes,parent_num",
            "0,0,\"\",",
        ).inOrder()
        assertThat(engineAsked()).containsExactly("devices", "devices", "start_device", "hierarchy").inOrder()
        // It is started by what the engine calls it, and how the engine reaches a device is handed on.
        assertThat(Files.readAllLines(requests)[2]).contains(""""params":{"device":"fake-3","options":{"driver_host_port":7100}}""")
        assertThat(asked()).contains(""""device":"fake-3"""")
    }

    @Test
    fun `a device like those of Maestro Cloud is started for the platform the user enters`() {
        val client = hierarchy("hierarchy", up = "nothing", stdin = "1\nAndroid\n")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).contains("Please specify a device platform [android, ios, web]:")
        assertThat(Files.readString(stdout)).contains("Launching Android emulator...")
        assertThat(engineAsked()).containsExactly("devices", "start_device", "devices", "hierarchy").inOrder()
        assertThat(Files.readAllLines(requests)[1]).contains(""""method":"start_device","params":{"options":{"platform":"android"}}""")
        // The engine says what the device it started is called.
        assertThat(asked()).contains(""""device":"fake-9"""")

        // The platform the user named with the command is not asked for again.
        Files.delete(requests)
        val named = hierarchy("--platform", "ios", "hierarchy", up = "nothing", stdin = "1\n")
        assertWithMessage(clientErrors()).that(named.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout)).contains("Launching iOS simulator...")
        assertThat(Files.readAllLines(requests)[1]).contains(""""options":{"platform":"ios"}""")
    }

    @Test
    fun `a device the engine does not know, or a platform there is not, is said`() {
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
