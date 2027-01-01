package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.writeText

internal class FlowSuiteConfigTest {

    @TempDir
    lateinit var folder: Path

    @Test
    fun `a config built with nothing selects the top folder, with no tags and no order`() {
        val config = FlowSuiteConfig()

        assertThat(config.flows).containsExactly("*")
        assertThat(config.includeTags).isEmpty()
        assertThat(config.excludeTags).isEmpty()
        assertThat(config.executionOrder).isNull()
    }

    @Test
    fun `an execution order continues on failure unless told otherwise`() {
        assertThat(ExecutionOrder(flowsOrder = listOf("flowA")).continueOnFailure).isTrue()
    }

    @Test
    fun `an empty file gives the defaults`() {
        assertThat(read(file(""))).isEqualTo(FlowSuiteConfig())
        assertThat(read(file("\n"))).isEqualTo(FlowSuiteConfig())
        assertThat(read(file("# nothing set yet\n"))).isEqualTo(FlowSuiteConfig())
    }

    @Test
    fun `keys the runner does not use are ignored`() {
        val config = read(
            file(
                """
                testOutputDir: build/maestro
                baselineBranch: main
                disableRetries: true
                customField: Custom Value
                notifications:
                  email:
                    recipients:
                      - someone@example.com
                platform:
                  ios:
                    disableAnimations: true
                """.trimIndent(),
            ),
        )

        assertThat(config).isEqualTo(FlowSuiteConfig())
    }

    @Test
    fun `flows is read as a list of globs`() {
        val config = read(file("flows:\n  - featureA/*\n  - '!featureA/skip.yaml'\n"))

        assertThat(config.flows).containsExactly("featureA/*", "!featureA/skip.yaml").inOrder()
    }

    @Test
    fun `a single value stands for a list of one`() {
        val config = read(file("flows: featureA/*\nincludeTags: smoke\nexcludeTags: slow\n"))

        assertThat(config).isEqualTo(FlowSuiteConfig(flows = listOf("featureA/*"), includeTags = listOf("smoke"), excludeTags = listOf("slow")))
    }

    @Test
    fun `includeTags and excludeTags are read as lists`() {
        val config = read(file("includeTags:\n  - smoke\n  - login\nexcludeTags:\n  - slow\n  - 2\n"))

        assertThat(config.includeTags).containsExactly("smoke", "login").inOrder()
        assertThat(config.excludeTags).containsExactly("slow", "2").inOrder()
    }

    @Test
    fun `a key written with no value keeps its default`() {
        val config = read(file("flows:\nincludeTags:\nexcludeTags:\nexecutionOrder:\n"))

        assertThat(config).isEqualTo(FlowSuiteConfig())
    }

    @Test
    fun `executionOrder is read with its flows in order`() {
        val config = read(file("executionOrder:\n  flowsOrder:\n    - flowB\n    - flowA\n"))

        assertThat(config.executionOrder).isEqualTo(ExecutionOrder(flowsOrder = listOf("flowB", "flowA"), continueOnFailure = true))
    }

    @Test
    fun `continueOnFailure is true when missing, what is written when written, and false when written with no value`() {
        fun continueOnFailure(line: String) =
            read(file("executionOrder:\n  flowsOrder:\n    - flowA\n$line")).executionOrder?.continueOnFailure

        assertThat(continueOnFailure("")).isTrue()
        assertThat(continueOnFailure("  continueOnFailure: true\n")).isTrue()
        assertThat(continueOnFailure("  continueOnFailure: false\n")).isFalse()
        assertThat(continueOnFailure("  continueOnFailure:\n")).isFalse()
        assertThat(continueOnFailure("  continueOnFailure: null\n")).isFalse()
    }

    @Test
    fun `an executionOrder with no flows orders nothing`() {
        val config = read(file("executionOrder:\n  continueOnFailure: false\n"))

        assertThat(config.executionOrder).isEqualTo(ExecutionOrder(flowsOrder = emptyList(), continueOnFailure = false))
    }

    @Test
    fun `a file that is not valid YAML is an error that names the file`() {
        val file = file("flows: [unclosed\n")

        val error = assertThrows<FlowSuiteLoadException> { FlowSuiteConfig.fromFile(file) }

        assertThat(error).hasMessageThat().startsWith("The config file ${file.absolutePathString()} is not valid YAML: ")
    }

    @Test
    fun `a file that does not hold keys and values is an error that names the file`() {
        val file = file("- flowA\n- flowB\n")

        val error = assertThrows<FlowSuiteLoadException> { FlowSuiteConfig.fromFile(file) }

        assertThat(error).hasMessageThat()
            .isEqualTo("The config file ${file.absolutePathString()} cannot be used: it must hold keys and values, but holds a list")
    }

    @Test
    fun `a value of the wrong shape for a key the runner uses is an error that names the file and the key`() {
        fun message(text: String): String {
            val file = file(text)
            val error = assertThrows<FlowSuiteLoadException> { FlowSuiteConfig.fromFile(file) }
            return checkNotNull(error.message).removePrefix("The config file ${file.absolutePathString()} cannot be used: ")
        }

        assertThat(message("flows:\n  nested: value\n")).isEqualTo("flows must be a list of strings, but is keys and values")
        assertThat(message("includeTags:\n  - [a, b]\n")).isEqualTo("includeTags must be a list of strings, but is a list")
        assertThat(message("excludeTags:\n  - a: b\n")).isEqualTo("excludeTags must be a list of strings, but is a list")
        assertThat(message("executionOrder: flowA\n")).isEqualTo("executionOrder must hold keys and values, but is `flowA`")
        assertThat(message("executionOrder:\n  flowsOrder:\n    a: b\n"))
            .isEqualTo("executionOrder.flowsOrder must be a list of strings, but is keys and values")
        assertThat(message("executionOrder:\n  continueOnFailure: 3\n"))
            .isEqualTo("executionOrder.continueOnFailure must be true or false, but is `3`")
    }

    @Test
    fun `a file that is not there is an error that names the file`() {
        val missing = folder.resolve("missing.yaml")

        val error = assertThrows<FlowSuiteLoadException> { FlowSuiteConfig.fromFile(missing) }

        assertThat(error).hasMessageThat().startsWith("The config file ${missing.absolutePathString()} could not be read: ")
    }

    @Test
    fun `a config read from a file remembers the file, and one built in code has none`() {
        val file = file("flows: '**'\n")
        val empty = file("")

        assertThat(FlowSuiteConfig.fromFile(file).file).isEqualTo(file)
        assertThat(FlowSuiteConfig.fromFile(empty).file).isEqualTo(empty)
        assertThat(FlowSuiteConfig().file).isNull()
    }

    /** What a file says about selection, without the file it was read from. */
    private fun read(file: Path): FlowSuiteConfig = FlowSuiteConfig.fromFile(file).copy(file = null)

    private var files = 0

    private fun file(text: String): Path = folder.resolve("config-${files++}.yaml").apply { writeText(text) }
}
