package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.InvalidFlowException
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.execute
import maestro.flowexecutor.maestro3.behavior.inWorkspace
import maestro.flowexecutor.maestro3.behavior.load
import maestro.flowexecutor.maestro3.behavior.read
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes.COMMAND_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes.COMMAND_UNKNOWN
import maestro.flowexecutor.maestro3.commands.Maestro3DiagnosticCodes.KEY_NOT_BUILT
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.APP_ID_MISSING
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * What the loader says about a flow that does not load, and which flows do load. YAML text in, diagnostics out.
 *
 * The flow is `flow.yaml`: `appId:` is line 1, `---` line 2 and the first command line 3. A message is held to
 * the words the rule gives it, not to a whole sentence, and ignoring case and backticks: the syntax doc writes
 * "a Point has no timeout" and "timeout takes a number", and a loader that says so word for word is right.
 * Where the rule does not say which line of a command a problem is on, the case accepts any line of that
 * command.
 */
class LoadTest {

    @Test
    fun `assertVisible has no repeat`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                text: Welcome
                repeat: 3
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "assertVisible")
        assertSays(problem.message, "has no")
        assertSays(problem.message, "repeat")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `a point takes no timeout`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                point: ["50%", "50%"]
                timeout: 3000
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "point has no")
        assertSays(problem.message, "timeout")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `the string form of a point is rejected`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                point: "50%,50%"
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, """["50%", "50%"]""")
        assertThat(problem.line).isIn(3..4)
    }

    @Test
    fun `a point of bare numbers says to write a percent`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: [50, 50]
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, """"50%"""")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `inputText takes no element keys`() {
        val flow = """
            appId: com.example
            ---
            - inputText:
                text: hello
                id: email
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "inputText")
        assertSays(problem.message, "focused field")
        assertSays(problem.message, "element")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `timeout takes a number`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                text: Done
                timeout: abc
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "timeout takes a number")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `times takes a whole number`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: abc
                commands:
                  - tapOn: A
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "times takes a whole number")
        assertThat(problem.line).isIn(3..4)
    }

    @Test
    fun `maxRetries takes a whole number`() {
        val flow = """
            appId: com.example
            ---
            - retry:
                maxRetries: 2.5
                commands:
                  - tapOn: A
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "maxRetries takes a whole number")
        assertThat(problem.line).isIn(3..4)
    }

    @Test
    fun `optional takes true or false`() {
        val quoted = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: "yes"
        """
        val bare = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: yes
        """

        listOf(quoted, bare).forEach { flow ->
            val problem = theOnly(load(flow))

            assertSays(problem.message, "optional takes true or false")
            assertThat(problem.line).isIn(3..5)
        }
    }

    @Test
    fun `a script must be the whole value of a field that is not text`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                text: Done
                timeout: ${'$'}{S}000
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "${'$'}{S * 1000}")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `tapOn needs an element or a point`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: {}
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "tapOn")
        assertSays(problem.message, "needs an element or a point")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a selector needs one of the five keys`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                timeout: 3000
        """

        val problem = theOnly(load(flow))

        listOf("text", "visibleText", "accessibilityLabel", "placeholder", "id").forEach { key ->
            assertSays(problem.message, key)
        }
        assertThat(problem.line).isIn(3..4)
    }

    @Test
    fun `an unknown key lists the keys the command takes`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                colour: red
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "colour")
        listOf(
            "text", "visibleText", "accessibilityLabel", "placeholder", "id", "timeout", "stable", "point", "optional", "description",
        ).forEach { key ->
            assertSays(problem.message, key)
        }
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `an unknown header key lists the keys the header takes`() {
        val flow = """
            appId: com.example
            colour: red
            ---
            - tapOn: A
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "colour")
        listOf("appId", "name", "tags", "env", "onFlowStart", "onFlowComplete").forEach { key ->
            assertSays(problem.message, key)
        }
        assertThat(problem.line).isEqualTo(2)
    }

    @Test
    fun `a removed key says what to use`() {
        val whatToUse = mapOf(
            "retryTapIfNoChange: true" to "a tap taps once",
            "waitToSettleTimeoutMs: 500" to "nothing waits for the whole screen",
            "delay: 100" to "use a wait step",
        )

        whatToUse.forEach { (removed, says) ->
            val flow = """
                appId: com.example
                ---
                - tapOn:
                    text: A
                    $removed
            """

            val problem = theOnly(load(flow))

            assertSays(problem.message, removed.substringBefore(":"))
            assertSays(problem.message, says)
            assertThat(problem.line).isIn(3..5)
        }
    }

    @Test
    fun `a removed command says what to use`() {
        val flow = """
            appId: com.example
            ---
            - extendedWaitUntil:
                visible: Welcome
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "extendedWaitUntil")
        assertSays(problem.message, "assertVisible")
        assertSays(problem.message, "timeout")
        assertThat(problem.line).isIn(3..4)
    }

    @Test
    fun `a command the spike has not built says so`() {
        listOf("swipe" to "- swipe: LEFT", "assertNotVisible" to "- assertNotVisible: Welcome").forEach { (command, written) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            assertThat(problem.code).isEqualTo(COMMAND_NOT_BUILT)
            assertSays(problem.message, command)
            assertSays(problem.message, "not built yet")
            assertThat(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `a command nobody knows is unknown`() {
        val flow = """
            appId: com.example
            ---
            - explode
        """

        val problem = theOnly(load(flow))

        assertThat(problem.code).isEqualTo(COMMAND_UNKNOWN)
        assertSays(problem.message, "explode")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a key the spike has not built says so`() {
        val notBuilt = mapOf(
            "permissions" to "- launchApp: {permissions: {location: allow}}",
            "clearState" to "- launchApp: {clearState: true}",
            "repeat" to "- tapOn: {text: A, repeat: 2}",
            "below" to "- tapOn: {text: A, below: Header}",
            "childOf" to "- tapOn: {text: A, childOf: {id: list}}",
            "index" to "- tapOn: {text: A, index: 1}",
            "enabled" to "- tapOn: {text: A, enabled: true}",
            "selected" to "- tapOn: {text: A, selected: true}",
            // 3.0 lets a retry name a file. The commands are there so that the key is the flow's one problem.
            "file" to "- retry: {maxRetries: 2, file: login.yaml, commands: [{tapOn: A}]}",
        )

        notBuilt.forEach { (key, written) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            assertWithMessage(written).that(problem.code).isEqualTo(KEY_NOT_BUILT)
            assertSays(problem.message, key)
            assertSays(problem.message, "not built yet")
            assertThat(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `a file path cannot be a script`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: ${'$'}{FILE}
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "file path is read when the flow loads")
        assertThat(problem.line).isEqualTo(3)
    }

    /** A script as a whole value, a script inside text, and a script in a condition: each is checked. */
    @Test
    fun `a JS typo is a load diagnostic`() {
        val wholeValue = """
            appId: com.example
            ---
            - tapOn: Login
            - inputText: ${'$'}{1 +}
        """
        val insideText = """
            appId: com.example
            ---
            - tapOn: Login
            - inputText: "user ${'$'}{2 *} of ${'$'}{3}"
        """
        val inACondition = """
            appId: com.example
            ---
            - tapOn: Login
            - runFlow:
                when:
                  true: ${'$'}{4 -}
                commands:
                  - tapOn: A
        """

        listOf(wholeValue to "1 +", insideText to "2 *", inACondition to "4 -").forEach { (flow, script) ->
            val problem = theOnly(load(flow))

            assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
            assertThat(problem.line).isIn(4..8)
            assertSays(problem.message, script)
        }
        assertThat(theOnly(load(wholeValue)).line).isEqualTo(4)
    }

    /** The loader reads a literal with the parser the conversion table uses, so a range holds for a literal too. */
    @Test
    fun `a literal out of its range is a load problem`() {
        val outOfRange = mapOf(
            "- tapOn: [\"150%\", \"50%\"]" to null,
            "- tapOn: {point: [\"50%\", \"-1%\"]}" to "point",
            "- assertVisible: {text: Done, timeout: -1}" to "timeout",
        )

        outOfRange.forEach { (written, key) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            assertWithMessage(written).that(problem.line).isEqualTo(3)
            if (key != null) assertSays(problem.message, key)
        }
    }

    @Test
    fun `times and maxRetries below zero are load problems`() {
        val belowZero = mapOf(
            "- repeat: {times: -1, commands: [{tapOn: A}]}" to "times",
            "- retry: {maxRetries: -1, commands: [{tapOn: A}]}" to "maxRetries",
        )

        belowZero.forEach { (written, key) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            assertWithMessage(written).that(problem.line).isEqualTo(3)
            assertSays(problem.message, key)
        }
    }

    @Test
    fun `every problem is reported in one pass, each with its file and line`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: {}
            - tapOn: Login
            - swipe: LEFT
            - tapOn: Continue
            - explode
        """

        val problems = load(flow)

        assertThat(problems.map { it.file.fileName.toString() to it.line })
            .containsExactly("flow.yaml" to 3, "flow.yaml" to 5, "flow.yaml" to 7)
    }

    @Test
    fun `a missing subflow is a problem at the runFlow line`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: gone.yaml
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "gone.yaml")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a problem in a subflow names the subflow's file`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val sub = """
            - tapOn: Login
            - tapOn: {}
        """

        val problem = theOnly(load(flow, files = mapOf("sub.yaml" to sub)))

        assertSays(problem.message, "needs an element or a point")
        assertThat(problem.file.fileName.toString()).isEqualTo("sub.yaml")
        assertThat(problem.line).isEqualTo(2)
    }

    @Test
    fun `a runFlow cycle is a problem`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: b.yaml
        """
        val b = """
            - runFlow: flow.yaml
        """

        val problem = theOnly(load(flow, files = mapOf("b.yaml" to b)))

        assertSays(problem.message, "flow.yaml")
        assertSays(problem.message, "b.yaml")
    }

    @Test
    fun `a subflow outside the workspace root is rejected`() {
        val problems = inWorkspace(mapOf("x.yaml" to "- tapOn: A")) { outside ->
            val flow = """
                appId: com.example
                ---
                - runFlow: ../${outside.fileName}/x.yaml
            """

            load(flow)
        }

        val problem = theOnly(problems)
        assertSays(problem.message, "outside the workspace")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a subflow reached through a link that points outside is rejected`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: linked.yaml
        """

        val problems = inWorkspace(mapOf("x.yaml" to "- tapOn: A")) { outside ->
            load(flow, links = mapOf("linked.yaml" to outside.resolve("x.yaml")))
        }

        val problem = theOnly(problems)
        assertSays(problem.message, "outside the workspace")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a missing script is a problem at the runScript line`() {
        val flow = """
            appId: com.example
            ---
            - runScript: gone.js
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "gone.js")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a script outside the workspace root is rejected`() {
        val problems = inWorkspace(mapOf("x.js" to "output.x = 1")) { outside ->
            val flow = """
                appId: com.example
                ---
                - runScript: ../${outside.fileName}/x.js
            """

            load(flow)
        }

        val problem = theOnly(problems)
        assertSays(problem.message, "outside the workspace")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a script reached through a link that points outside is rejected`() {
        val flow = """
            appId: com.example
            ---
            - runScript: linked.js
        """

        val problems = inWorkspace(mapOf("x.js" to "output.x = 1")) { outside ->
            load(flow, links = mapOf("linked.js" to outside.resolve("x.js")))
        }

        val problem = theOnly(problems)
        assertSays(problem.message, "outside the workspace")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a flow file outside the workspace root does not load`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: Login
        """

        inWorkspace(mapOf("flow.yaml" to flow)) { outside ->
            val outsideTheRoot = { given: FlowFile -> FlowFile(outside.resolve("flow.yaml"), given.workspaceRoot) }

            val problem = theOnly(load(flow, flowFile = outsideTheRoot))
            assertSays(problem.message, "outside the workspace")

            assertThrows<InvalidFlowException> { read(flow, flowFile = outsideTheRoot) }

            val execution = execute(flow, flowFile = outsideTheRoot)
            assertThat(execution.failure).isInstanceOf(FlowInvalid::class.java)
            assertThat((execution.failure as FlowInvalid).diagnostics.map { it.message }).containsExactly(problem.message)
            assertThat(execution.verdict).isEqualTo(Verdict.Failed)
            assertThat(execution.steps).isEmpty()
        }
    }

    @Test
    fun `malformed YAML is one problem at the reader's position`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: Login
            - tapOn: [
        """

        val problem = theOnly(load(flow))

        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(4)
        assertThat(problem.column).isNotNull()
    }

    @Test
    fun `a saved flow with no appId does not load, and unsaved text does`() {
        val flow = """
            - tapOn: Login
        """

        val saved = load(flow)
        val unsaved = load(flow, flowFile = { it.copy(text = flow.trimIndent()) })

        assertThat(theOnly(saved).code).isEqualTo(APP_ID_MISSING)
        assertThat(unsaved).isEmpty()
    }

    @Test
    fun `a file used only as a subflow needs no appId`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
        """
        val sub = """
            - tapOn: Login
        """

        val problems = load(flow, files = mapOf("sub.yaml" to sub))

        assertThat(problems).isEmpty()
    }

    @Test
    fun `shorthand, a string is an element by text and an array is a point`() {
        val shorthand = """
            appId: com.example
            ---
            - tapOn: Login
            - tapOn: ["50%", "50%"]
        """
        val written = """
            appId: com.example
            ---
            - tapOn:
                text: Login
            - tapOn:
                point: ["50%", "50%"]
        """

        assertThat(load(shorthand)).isEmpty()
        assertThat(read(shorthand).commands.map { it.description }).isEqualTo(read(written).commands.map { it.description })
        assertThat(read(shorthand).commands.map { it.description }.first()).isEqualTo("""tapOn "Login"""")
    }

    @Test
    fun `shorthand, a bare value is the command's main argument`() {
        val flow = """
            appId: com.example
            ---
            - inputText: "hello"
            - launchApp: com.example
            - runFlow: login.yaml
        """
        val files = mapOf("login.yaml" to "- tapOn: Login")

        assertThat(load(flow, files)).isEmpty()
        assertThat(read(flow, files).commands.map { it.description })
            .containsExactly("""inputText "hello"""", "launchApp com.example", "runFlow login.yaml")
            .inOrder()
    }

    @Test
    fun `repeat and retry have no shorthand`() {
        listOf("repeat" to "- repeat: 3", "retry" to "- retry: 2").forEach { (command, written) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            assertSays(problem.message, command)
            assertSays(problem.message, "has no shorthand")
            assertThat(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `repeat needs times or while`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                commands:
                  - tapOn: A
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "repeat")
        assertSays(problem.message, "needs")
        assertSays(problem.message, "times")
        assertSays(problem.message, "while")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `runFlow with neither a file nor commands is rejected`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                env:
                  X: a
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "runFlow")
        assertSays(problem.message, "needs a file or")
        assertSays(problem.message, "commands")
        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `runFlow with a file and commands is rejected`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                file: sub.yaml
                commands:
                  - tapOn: A
        """

        val problem = theOnly(load(flow, files = mapOf("sub.yaml" to "- tapOn: Login")))

        assertSays(problem.message, "runFlow")
        assertSays(problem.message, "takes a file or")
        assertSays(problem.message, "not both")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `label is removed and the error says to use description`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                label: x
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "label")
        assertSays(problem.message, "is now")
        assertSays(problem.message, "description")
        assertThat(problem.line).isIn(3..5)
    }

    /** Holds [message] to [words], ignoring case and backticks. */
    private fun assertSays(message: String, words: String) {
        assertWithMessage("the message: %s", message).that(plain(message)).contains(plain(words))
    }

    private fun plain(text: String): String = text.replace("`", "").lowercase()

    /** The flow's one problem. It fails, with every message, when there is none or more than one. */
    private fun theOnly(problems: List<Diagnostic>): Diagnostic {
        val found = problems.map { "${it.file.fileName}:${it.line}: ${it.message}" }
        assertWithMessage("the flow's problems: %s", found).that(problems).hasSize(1)
        return problems.single()
    }
}
