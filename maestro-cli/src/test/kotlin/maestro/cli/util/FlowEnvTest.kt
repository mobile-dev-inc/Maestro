package maestro.cli.util

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import uk.org.webcompere.systemstubs.environment.EnvironmentVariables
import uk.org.webcompere.systemstubs.jupiter.SystemStub
import uk.org.webcompere.systemstubs.jupiter.SystemStubsExtension

@ExtendWith(SystemStubsExtension::class)
class FlowEnvTest {

    @SystemStub
    private val shell = EnvironmentVariables()

    @Test
    fun `gives what the caller named, and the variables Maestro sets itself`() {
        val env = FlowEnv.external(mapOf("USERNAME" to "someone"), deviceId = "emulator-5554")

        assertThat(env).containsAtLeast(
            "USERNAME", "someone",
            "MAESTRO_DEVICE_UDID", "emulator-5554",
            "MAESTRO_SHARD_ID", "1",
            "MAESTRO_SHARD_INDEX", "0",
        )
        // The executor names the flow's file, as only it knows which file that is.
        assertThat(env).doesNotContainKey("MAESTRO_FILENAME")
    }

    @Test
    fun `adds the shell's MAESTRO variables, and no other variable of the shell`() {
        shell.set("MAESTRO_APP_ID", "com.example")
        shell.set("HOME_PAGE", "https://example.com")

        val env = FlowEnv.external(emptyMap(), deviceId = null)

        assertThat(env).containsEntry("MAESTRO_APP_ID", "com.example")
        assertThat(env).doesNotContainKey("HOME_PAGE")
    }

    @Test
    fun `a variable the caller named wins over the shell's`() {
        shell.set("MAESTRO_APP_ID", "com.example.shell")

        val env = FlowEnv.external(mapOf("MAESTRO_APP_ID" to "com.example.given"), deviceId = null)

        assertThat(env).containsEntry("MAESTRO_APP_ID", "com.example.given")
    }

    @Test
    fun `leaves out a MAESTRO variable the shell has as empty`() {
        shell.set("MAESTRO_EMPTY", "")

        assertThat(FlowEnv.external(emptyMap(), deviceId = null)).doesNotContainKey("MAESTRO_EMPTY")
    }

    @Test
    fun `the variables Maestro sets itself win over the caller's and the shell's`() {
        shell.set("MAESTRO_SHARD_ID", "7")
        shell.set("MAESTRO_DEVICE_UDID", "from-the-shell")

        val env = FlowEnv.external(mapOf("MAESTRO_SHARD_INDEX" to "9"), deviceId = "emulator-5554")

        assertThat(env).containsAtLeast(
            "MAESTRO_SHARD_ID", "1",
            "MAESTRO_SHARD_INDEX", "0",
            "MAESTRO_DEVICE_UDID", "emulator-5554",
        )
    }

    @Test
    fun `names no device when none is known`() {
        assertThat(FlowEnv.external(emptyMap(), deviceId = null)).doesNotContainKey("MAESTRO_DEVICE_UDID")
        assertThat(FlowEnv.external(emptyMap(), deviceId = " ")).doesNotContainKey("MAESTRO_DEVICE_UDID")
    }

    @Test
    fun `withShell adds the shell's variables and none of Maestro's own`() {
        shell.set("MAESTRO_APP_ID", "com.example")

        val env = FlowEnv.withShell(mapOf("USERNAME" to "someone"))

        assertThat(env).containsEntry("USERNAME", "someone")
        assertThat(env).containsEntry("MAESTRO_APP_ID", "com.example")
        assertThat(env).doesNotContainKey("MAESTRO_SHARD_ID")
    }
}
