package maestro.flowrunner

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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

    /**
     * What the reader `WorkspaceExecutionPlanner.plan` uses makes of each of these files, for the keys the
     * runner uses. The values were taken from running that reader on these texts. It gives a list of `null`
     * for a list with an empty item, which is written `"null"` here, and it gives `continueOnFailure` as
     * null for a value that is empty, which the planner takes as "do not continue".
     */
    @Test
    fun `a config file means here what it means to the planner's reader`() {
        fun order(vararg flowsOrder: String, continueOnFailure: Boolean = true) =
            FlowSuiteConfig(executionOrder = ExecutionOrder(flowsOrder.toList(), continueOnFailure))
        val cases = mapOf(
            "{}\n" to FlowSuiteConfig(),
            "flows: a/*\n" to FlowSuiteConfig(flows = listOf("a/*")),
            "flows:\n  - a\n  - '!b'\n" to FlowSuiteConfig(flows = listOf("a", "!b")),
            "flows:\n" to FlowSuiteConfig(),
            "flows: []\n" to FlowSuiteConfig(flows = emptyList()),
            "flows:\n  - 1\n  - true\n  - 1.5\n" to FlowSuiteConfig(flows = listOf("1", "true", "1.5")),
            "flows:\n  -\n" to FlowSuiteConfig(flows = listOf("null")),
            "includeTags: smoke\n" to FlowSuiteConfig(includeTags = listOf("smoke")),
            // One tag, which is the empty string.
            "includeTags: ''\n" to FlowSuiteConfig(includeTags = listOf("")),
            "includeTags:\n  - smoke\n  -\n" to FlowSuiteConfig(includeTags = listOf("smoke", "null")),
            "excludeTags:\n  -\n" to FlowSuiteConfig(excludeTags = listOf("null")),
            "excludeTags: ~\n" to FlowSuiteConfig(),
            "executionOrder:\n" to FlowSuiteConfig(),
            "executionOrder: {}\n" to order(),
            "executionOrder:\n  flowsOrder:\n    - a\n    - b\n" to order("a", "b"),
            "executionOrder:\n  flowsOrder: []\n" to order(),
            "executionOrder:\n  flowsOrder:\n    - 1\n    -\n" to order("1", "null"),
            "executionOrder:\n  continueOnFailure: true\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: false\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure:\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: null\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: 'true'\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: 'True'\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: 'TRUE'\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: True\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: 'false'\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: 'False'\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: yes\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: no\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: on\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: 1\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: 0\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: 2\n" to order(continueOnFailure = true),
            "executionOrder:\n  continueOnFailure: ''\n" to order(continueOnFailure = false),
            "executionOrder:\n  continueOnFailure: ' '\n" to order(continueOnFailure = false),
            "customField: x\nplatform:\n  ios:\n    disableAnimations: true\n" to FlowSuiteConfig(),
            // Only the first document of a file is read, and a key written twice has its last value.
            "flows: a\n---\nflows: b\n" to FlowSuiteConfig(flows = listOf("a")),
            "flows: a\nflows: b\n" to FlowSuiteConfig(flows = listOf("b")),
        )

        cases.forEach { (text, expected) ->
            assertWithMessage("The config read from:\n$text").that(readOrError(text)).isEqualTo(expected)
        }
    }

    @Test
    fun `a config file the planner's reader rejects for a key the runner uses is an error that names the file`() {
        val rejected = listOf(
            "# nothing set yet\n",
            "flows: [unclosed\n",
            "- a\n- b\n",
            "hello\n",
            "flows: 5\n",
            "flows: true\n",
            "flows:\n  a: b\n",
            "flows:\n  - [a, b]\n",
            "flows:\n  - a: b\n",
            "executionOrder: flowA\n",
            "executionOrder: ''\n",
            "executionOrder:\n  - a\n",
            "executionOrder:\n  flowsOrder: a\n",
            "executionOrder:\n  flowsOrder:\n",
            "executionOrder:\n  flowsOrder:\n    a: b\n",
            "executionOrder:\n  unknown: 1\n",
            "executionOrder:\n  continueOnFailure: 'yes'\n",
            "executionOrder:\n  continueOnFailure: 1.0\n",
            "executionOrder:\n  continueOnFailure: maybe\n",
            "executionOrder:\n  continueOnFailure: [true]\n",
        )

        rejected.forEach { text ->
            val file = file(text)
            val error = runCatching { FlowSuiteConfig.fromFile(file) }.exceptionOrNull()
            assertWithMessage("What reading this config threw:\n$text").that(error).isInstanceOf(FlowSuiteLoadException::class.java)
            assertWithMessage("The error for:\n$text").that(error).hasMessageThat()
                .startsWith("The config file ${file.absolutePathString()} cannot be used: ")
        }
    }

    /** The planner's reader rejects these: for a key the runner does not read, or for a document that is null. */
    @Test
    fun `a file that is wrong only where the runner does not read gives what it says about selection`() {
        val accepted = mapOf(
            "~\n" to FlowSuiteConfig(),
            "platform: nonsense\nflows: a\n" to FlowSuiteConfig(flows = listOf("a")),
            "testOutputDir: [a]\n" to FlowSuiteConfig(),
            "disableRetries: maybe\n" to FlowSuiteConfig(),
        )

        accepted.forEach { (text, expected) ->
            assertWithMessage("The config read from:\n$text").that(readOrError(text)).isEqualTo(expected)
        }
    }

    @Test
    fun `withCallerTags puts the caller's tags in front of the config's and keeps everything else`() {
        val file =
            file("flows: a\nincludeTags: configInclude\nexcludeTags: configExclude\nexecutionOrder:\n  flowsOrder:\n    - flowA\n")
        val config = FlowSuiteConfig.fromFile(file)

        val merged = config.withCallerTags(includeTags = listOf("callerInclude"), excludeTags = listOf("callerExclude"))

        assertThat(merged).isEqualTo(
            config.copy(includeTags = listOf("callerInclude", "configInclude"), excludeTags = listOf("callerExclude", "configExclude")),
        )
        assertThat(merged.file).isEqualTo(file)
        assertThat(FlowSuiteConfig().withCallerTags(listOf("a"), emptyList())).isEqualTo(FlowSuiteConfig(includeTags = listOf("a")))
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

    /** What a file with this text says about selection, or what reading it threw. */
    private fun readOrError(text: String): Any = runCatching { read(file(text)) }.getOrElse { it }

    /** What a file says about selection, without the file it was read from. */
    private fun read(file: Path): FlowSuiteConfig = FlowSuiteConfig.fromFile(file).copy(file = null)

    private var files = 0

    private fun file(text: String): Path = folder.resolve("config-${files++}.yaml").apply { writeText(text) }
}
