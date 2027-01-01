package maestro.flowexecutor.contract

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Paths

class InvalidFlowExceptionTest {

    @Test
    fun `the message has one line per diagnostic, with its file, line and message`() {
        val exception = InvalidFlowException(
            listOf(
                Diagnostic("unknown_command", "\"explode\" is not a command", Paths.get("/ws/flow.yaml"), line = 2, column = 1),
                Diagnostic("file_not_found", "/ws/sub.yaml does not exist", Paths.get("/ws/flow.yaml"), line = 5, column = null),
            ),
        )

        assertThat(exception.message).isEqualTo(
            "The flow does not load:\n" +
                "/ws/flow.yaml:2:1: \"explode\" is not a command\n" +
                "/ws/flow.yaml:5: /ws/sub.yaml does not exist",
        )
        assertThat(exception.diagnostics).hasSize(2)
    }

    @Test
    fun `the message says so when there are no diagnostics`() {
        assertThat(InvalidFlowException(emptyList()).message).isEqualTo("The flow does not load. No diagnostics were given.")
    }
}
