package maestro.cli.engine

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class FlowEnvTest {

    @Test
    fun `a flow is given the MAESTRO variables of the shell, unless the user set them or the run does`() {
        val env = FlowEnv.withShell(
            env = mapOf("APP_ID" to "com.example.app", "MAESTRO_FROM_BOTH" to "the user's"),
            shell = mapOf(
                "MAESTRO_FROM_SHELL" to "the shell's",
                "MAESTRO_FROM_BOTH" to "the shell's",
                "MAESTRO_EMPTY" to "",
                "MAESTRO_SHARD_ID" to "7",
                "MAESTRO_SHARD_INDEX" to "6",
                "HOME" to "/home/someone",
            ),
        )

        assertThat(env).containsExactly(
            "APP_ID", "com.example.app",
            "MAESTRO_FROM_BOTH", "the user's",
            "MAESTRO_FROM_SHELL", "the shell's",
        ).inOrder()
    }

    @Test
    fun `a flow is told which device of a run it is on, whatever the user says of that`() {
        val given = mapOf("APP_ID" to "com.example.app", "MAESTRO_SHARD_ID" to "7")

        assertThat(FlowEnv.forShard(given, shardIndex = 2))
            .containsExactly("APP_ID", "com.example.app", "MAESTRO_SHARD_ID", "3", "MAESTRO_SHARD_INDEX", "2")
        // A run on one device is the first, and only, of its devices.
        assertThat(FlowEnv.forShard(given, shardIndex = null))
            .containsExactly("APP_ID", "com.example.app", "MAESTRO_SHARD_ID", "1", "MAESTRO_SHARD_INDEX", "0")
    }
}
