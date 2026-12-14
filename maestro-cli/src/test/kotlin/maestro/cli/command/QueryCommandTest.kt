package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.cli.ClientProcess
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * `maestro query`, which the client runs itself: it chooses the device, and prints the elements the engine
 * answers. The engine is a fake one. See [ClientProcess].
 */
class QueryCommandTest : ClientProcess() {

    private fun query(vararg arguments: String, up: String? = null, stdin: String? = null): Exited =
        client(
            *arguments,
            stdin = stdin,
            environment = mapOf("FAKE_ENGINE_REQUESTS" to requests.toString()) + listOfNotNull(up?.let { "FAKE_ENGINE_UP" to it }),
        )

    private fun asked(): String = Files.readAllLines(requests).single { "\"method\":\"query\"" in it }

    @Test
    fun `prints how many elements match, and each as the engine has it`() {
        val client = query("query", "text", "Search")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout).lines().joinToString("\n")).isEqualTo(
            """
            Running on Fake Phone
            Matches: 2
            {
              "attributes" : {
                "text" : "Search"
              },
              "children" : [ ],
              "clickable" : true,
              "enabled" : null
            }
            {
              "attributes" : { },
              "children" : [ {
                "attributes" : {
                  "resource-id" : "search"
                },
                "children" : [ ]
              } ]
            }

            """.trimIndent()
        )
        // The command is on its way out, which is said after what it found.
        assertThat(clientErrors().trim()).startsWith("This command is deprecated. Download the Maestro Studio desktop app instead: https://studio.maestro.dev/")
        assertThat(engineAsked()).containsExactly("devices", "query").inOrder()
        assertThat(asked()).contains(""""params":{"device":"fake-1","text":"Search","options":{}}""")
        // The engine keeps no log of it.
        assertThat(engineStarted().arguments).isEmpty()
    }

    @Test
    fun `what the user asks for goes to the engine, by the names it has for it`() {
        val client = query(
            "--device", "fake-2", "--platform", "android", "--host", "10.0.0.2", "--port", "5038", "--driver-host-port", "7100", "--verbose",
            "query", "id", "search", "text", "Nothing", "--apple-team-id", "TEAM",
            up = "fake-1,fake-2",
        )

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout).trim()).isEqualTo("Matches: 0")
        assertThat(asked()).contains(
            """"params":{"device":"fake-2","text":"Nothing","id":"search","options":{"host":"10.0.0.2","port":5038,""" +
                """"driver_host_port":7100,"apple_team_id":"TEAM","platform":"android"}}"""
        )
        assertThat(engineStarted().arguments).containsExactly("--verbose")
    }

    @Test
    fun `something to look for is required, which takes no engine to say`() {
        val client = query("query")

        assertThat(client.exitCode).isEqualTo(2)
        assertThat(clientErrors()).startsWith("Must specify at least one search criteria")
        assertThat(Files.exists(report)).isFalse()
    }

    @Test
    fun `with more than one device up, the user is asked which`() {
        val client = query("query", "id", "search", up = "fake-1,fake-5", stdin = "2\n")

        assertWithMessage(clientErrors()).that(client.exitCode).isEqualTo(0)
        assertThat(Files.readString(stdout).lines().filter { it.isNotBlank() }.takeWhile { !it.startsWith("Matches") }).containsExactly(
            "Android",
            "[1] Fake Phone",
            "iOS",
            "[2] Fake iPhone",
            "Multiple running devices detected. Choose a device to run on.",
            "Enter a number from the list above:",
        ).inOrder()
        assertThat(asked()).contains(""""device":"fake-5"""")

        // The platform says which, where it leaves one.
        Files.delete(requests)
        val phone = query("--platform", "android", "query", "id", "search", up = "fake-1,fake-5")
        assertWithMessage(clientErrors()).that(phone.exitCode).isEqualTo(0)
        assertThat(asked()).contains(""""device":"fake-1"""")
    }

    @Test
    fun `a device the engine does not know, or one that goes wrong, is said`() {
        val unknown = query("--device", "nowhere", "query", "id", "search")
        assertThat(unknown.exitCode).isEqualTo(1)
        assertThat(clientErrors().trim()).isEqualTo("Device with id nowhere is not connected")
        assertThat(Files.readString(stdout).trim()).isEmpty()
    }
}
