package maestro.flowexecutor.maestro3.commands

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/** The order of the three sources of the variables a flow starts with. */
class StartingScopeTest {

    @Test
    fun `external wins over the flow's env, which wins over base`() {
        val env = startingEnv(
            base = mapOf("A" to "base", "B" to "base"),
            flowEnv = mapOf("B" to "flow", "C" to "flow"),
            external = mapOf("C" to "ext"),
        )

        assertThat(env).isEqualTo(mapOf("A" to "base", "B" to "flow", "C" to "ext"))
    }

    @Test
    fun `a key only in base survives`() {
        val env = startingEnv(
            base = mapOf("MAESTRO_FILENAME" to "login"),
            flowEnv = mapOf("USER" to "flow"),
            external = mapOf("USER" to "ext"),
        )

        assertThat(env).isEqualTo(mapOf("MAESTRO_FILENAME" to "login", "USER" to "ext"))
    }
}
