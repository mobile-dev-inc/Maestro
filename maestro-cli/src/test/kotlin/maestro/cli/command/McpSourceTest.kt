package maestro.cli.command

import com.google.common.truth.Truth.assertThat
import maestro.cli.analytics.Analytics
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import picocli.CommandLine

class McpSourceTest {

    @AfterEach
    fun reset() {
        Analytics.source = null
    }

    @Test
    fun `parses sources`() {
        mapOf(
            "droidcon" to "droidcon",
            "User_42" to "user_42",
            "a-b" to "a-b",
            "a".repeat(64) to "a".repeat(64),
            "" to null,
            "a b" to null,
            "x@y.com" to null,
            "/tmp/x" to null,
            "a".repeat(65) to null,
        ).forEach { (raw, expected) -> assertThat(parseSource(raw)).isEqualTo(expected) }
    }

    @Test
    fun `maestro mcp sets the source`() {
        CommandLine(McpCommand()).parseArgs("--no-viewer", "SF")

        assertThat(Analytics.source).isEqualTo("sf")
    }
}
