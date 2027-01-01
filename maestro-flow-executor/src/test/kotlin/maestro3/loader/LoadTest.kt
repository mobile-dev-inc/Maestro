package maestro.flowexecutor.maestro3.loader

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import maestro.flowexecutor.contract.Diagnostic
import maestro.flowexecutor.contract.FailureCodes.FLOW_INVALID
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
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.VALUE_INVALID
import maestro.flowexecutor.maestro3.executor.Maestro3FlowExecutor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.nio.file.Files
import java.time.Duration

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

        assertSays(problem.message, "script")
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

    /** A loop over nothing has no step in it, so nothing in it could end it or see a cancel. */
    @Test
    fun `repeat and retry with an empty list of commands do not load`() {
        val commands = listOf(
            "repeat" to "- repeat: {times: 2, commands: []}",
            "retry" to "- retry: {maxRetries: 1, commands: []}",
        )

        commands.forEach { (name, command) ->
            val problem = theOnly(load("appId: com.example\n---\n$command"))

            assertSays(problem.message, name)
            assertSays(problem.message, "commands")
            assertSays(problem.message, "at least one command")
            assertThat(problem.line).isEqualTo(3)
        }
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

    @Test
    fun `a key written twice in one map is a problem at the second one`() {
        val underACommand = """
            appId: com.example
            ---
            - tapOn:
                text: A
                timeout: 100
                text: B
        """
        val inTheHeader = """
            appId: com.example
            name: One
            name: Two
            ---
            - tapOn: A
        """
        val inEnv = """
            appId: com.example
            env:
              USER: a
              USER: b
            ---
            - tapOn: A
        """

        assertThat(load(underACommand.replace("text: B", "id: B"))).isEmpty()
        listOf(Triple(underACommand, "text", 6), Triple(inTheHeader, "name", 3), Triple(inEnv, "USER", 4)).forEach { (flow, key, line) ->
            val problem = theOnly(load(flow))

            assertSays(problem.message, key)
            assertThat(problem.line).isEqualTo(line)
        }
    }

    @Test
    fun `a selector key beside a point says the two cannot be combined`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                point: ["50%", "50%"]
                id: submit
        """

        val problem = theOnly(load(flow))

        assertSays(problem.message, "id")
        assertSays(problem.message, "point")
        assertSays(problem.message, "cannot be combined")
        assertThat(problem.line).isIn(3..5)
    }

    @Test
    fun `a file that is not a list of commands, with a header or without, does not load`() {
        val notAFlow = mapOf(
            "a header alone" to "appId: com.example",
            "one value" to "tapOn",
            "nothing" to "",
            "three documents" to "appId: com.example\n---\n- tapOn: A\n---\n- tapOn: B",
            "a list for a header" to "- tapOn: A\n---\n- tapOn: B",
        )

        assertThat(load("appId: com.example\n---\n- tapOn: A")).isEmpty()
        notAFlow.forEach { (what, flow) ->
            val problem = theOnly(load(flow))

            assertWithMessage(what).that(problem.line).isEqualTo(1)
            assertWithMessage(what).that(problem.code).isEqualTo(FLOW_INVALID)
        }
    }

    @Test
    fun `a map key that is not one value does not load`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                ? [text, id]
                : Login
        """

        val problem = theOnly(load(flow))

        assertThat(problem.line).isEqualTo(4)
    }

    @Test
    fun `an anchor that contains itself does not load`() {
        val used = """
            appId: com.example
            ---
            - tapOn: &login
                text: Login
            - tapOn: *login
        """
        val insideItself = """
            appId: com.example
            ---
            - tapOn: &login
                text: Login
                id: *login
        """

        assertThat(load(used)).isEmpty()
        val problem = theOnly(load(insideItself))

        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `a command with a required value missing says what it needs`() {
        val needs = mapOf(
            "- inputText" to listOf("inputText", "needs", "text"),
            "- takeScreenshot" to listOf("takeScreenshot", "needs", "name"),
            "- runScript" to listOf("runScript", "needs", "file"),
            "- retry: {maxRetries: 1}" to listOf("retry", "needs", "commands"),
            "- retry: {commands: [{tapOn: A}]}" to listOf("retry", "needs", "maxRetries"),
            "- runFlow: {when: {}, commands: [{tapOn: A}]}" to listOf("when", "needs", "visible", "notVisible", "true"),
        )

        needs.forEach { (written, says) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            says.forEach { assertSays(problem.message, it) }
            assertWithMessage(written).that(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `a header value of the wrong kind says what the key takes`() {
        val takes = mapOf(
            "tags: smoke" to listOf("tags", "list"),
            "env: production" to listOf("env", "map"),
            "onFlowStart: tapOn" to listOf("onFlowStart", "list", "commands"),
            "onFlowComplete: {tapOn: A}" to listOf("onFlowComplete", "list", "commands"),
        )

        takes.forEach { (written, says) ->
            val flow = """
                appId: com.example
                $written
                ---
                - tapOn: A
            """

            val problem = theOnly(load(flow))

            says.forEach { assertSays(problem.message, it) }
            assertWithMessage(written).that(problem.line).isEqualTo(2)
        }
    }

    @Test
    fun `a flow file that cannot be read does not load`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: Login
        """

        assertThat(load(flow)).isEmpty()
        val problem = theOnly(loadWithout(mapOf("flow.yaml" to flow), unreadable = listOf("flow.yaml")))

        assertSays(problem.message, "cannot be read")
        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
    }

    @Test
    fun `everything else the syntax doc removes says it is removed, and what to use`() {
        val removed = listOf(
            Triple("- scroll", "scroll", "swipe"),
            Triple("- scrollUntilVisible: {element: {text: A}}", "scrollUntilVisible", "swipeUntilVisible"),
            Triple("- waitForAnimationToEnd", "waitForAnimationToEnd", "waits"),
            Triple("- tapOn: {text: A, checked: true}", "checked", "not reliable across platforms"),
            Triple("- tapOn: {text: A, focused: true}", "focused", "not reliable across platforms"),
            Triple("- tapOn: {text: A, traits: button}", "traits", "removed"),
            Triple("- tapOn: {text: A, width: 100}", "width", "pixel sizes depend on the device"),
            Triple("- tapOn: {text: A, height: 100}", "height", "pixel sizes depend on the device"),
            Triple("- tapOn: {text: A, tolerance: 10}", "tolerance", "pixel sizes depend on the device"),
            Triple("- tapOn: {text: A, start: \"50%,80%\"}", "start", "use drag"),
            Triple("- tapOn: {text: A, end: \"50%,20%\"}", "end", "use drag"),
            Triple("- tapOn: {text: A, waitUntilVisible: true}", "waitUntilVisible", "waits for its element"),
            Triple("- tapOn: {text: A, css: \".login\"}", "css", "removed"),
            // A selector's keys are removed wherever a selector is written, not only under a tap.
            Triple("- assertVisible: {text: A, checked: true}", "checked", "not reliable across platforms"),
            Triple("- runFlow: {when: {visible: {text: A, focused: true}}, commands: [{tapOn: B}]}", "focused", "not reliable across platforms"),
        )

        removed.forEach { (written, name, says) ->
            val flow = """
                appId: com.example
                ---
                $written
            """

            val problem = theOnly(load(flow))

            assertWithMessage(written).that(problem.code).isNotEqualTo(COMMAND_UNKNOWN)
            assertSays(problem.message, name)
            assertSays(problem.message, "removed")
            assertSays(problem.message, says)
            assertWithMessage(written).that(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `unsaved text at a path outside the workspace root does not load`() {
        val text = """
            appId: com.example
            ---
            - tapOn: Login
        """.trimIndent()

        inWorkspace(emptyMap()) { outside ->
            val inside =
                load(text, flowFile = { FlowFile(it.workspaceRoot.resolve("unsaved.yaml"), it.workspaceRoot, text) })
            val problems = load(text, flowFile = { FlowFile(outside.resolve("unsaved.yaml"), it.workspaceRoot, text) })

            assertThat(inside).isEmpty()
            assertSays(theOnly(problems).message, "outside the workspace")
        }
    }

    @Test
    fun `a subflow used twice reports its problem once`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - runFlow: sub.yaml
        """
        val sub = """
            - tapOn: Login
            - tapOn: {}
        """

        assertThat(load(flow, files = mapOf("sub.yaml" to "- tapOn: Login"))).isEmpty()
        val problem = theOnly(load(flow, files = mapOf("sub.yaml" to sub)))

        assertThat(problem.file.fileName.toString()).isEqualTo("sub.yaml")
        assertThat(problem.line).isEqualTo(2)
    }

    @Test
    fun `a cycle is reported at the runFlow that closes it, with the files in order`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: Login
            - runFlow: b.yaml
        """
        val b = """
            - runFlow: flows/c.yaml
        """
        val c = """
            - tapOn: Back
            - tapOn: Again
            - runFlow: ../flow.yaml
        """

        val problem = theOnly(load(flow, files = mapOf("b.yaml" to b, "flows/c.yaml" to c)))

        assertThat(problem.file.fileName.toString()).isEqualTo("c.yaml")
        assertThat(problem.line).isEqualTo(3)
        val firstNamedAt = listOf("flow.yaml", "b.yaml", "c.yaml").map { problem.message.indexOf(it) }
        assertWithMessage("the message: %s", problem.message).that(firstNamedAt).doesNotContain(-1)
        assertWithMessage("the message: %s", problem.message).that(firstNamedAt).isInOrder()
    }

    @Test
    fun `a subflow or a script that cannot be read is a problem at the command's line`() {
        val flow = """
            appId: com.example
            ---
            - runFlow: sub.yaml
            - tapOn: Login
            - runScript: setup.js
        """
        val files = mapOf("flow.yaml" to flow, "sub.yaml" to "- tapOn: A", "setup.js" to "output.ready = true")

        assertThat(loadWithout(files, unreadable = emptyList())).isEmpty()
        val problems = loadWithout(files, unreadable = listOf("sub.yaml", "setup.js"))

        assertThat(problems.map { it.file.fileName.toString() to it.line }).containsExactly("flow.yaml" to 3, "flow.yaml" to 5)
        assertSays(problems.first().message, "sub.yaml")
        assertSays(problems.first().message, "cannot be read")
        assertSays(problems.last().message, "setup.js")
        assertSays(problems.last().message, "cannot be read")
    }

    @Test
    fun `a missing appId and a link problem are reported in the same pass`() {
        val flow = """
            - tapOn: Login
            - runFlow: gone.yaml
        """

        val problems = load(flow)

        assertThat(problems.map { it.code }).contains(APP_ID_MISSING)
        assertThat(problems).hasSize(2)
        val other = problems.single { it.code != APP_ID_MISSING }
        assertSays(other.message, "gone.yaml")
        assertThat(other.line).isEqualTo(2)
    }

    @Test
    fun `a path the filesystem cannot take is a problem at the command's line`() {
        // YAML reads "\0" as the NUL character, which no path can hold.
        listOf("runFlow" to "- runFlow: \"a\\0b.yaml\"", "runScript" to "- runScript: \"a\\0b.js\"").forEach { (command, written) ->
            val flow = """
                appId: com.example
                ---
                - tapOn: Login
                $written
            """

            val problem = theOnly(load(flow))

            assertSays(problem.message, command)
            assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
            assertWithMessage(written).that(problem.line).isEqualTo(4)
        }
    }

    @Test
    fun `a decode problem, a link problem and a missing appId are reported in the same pass`() {
        val flow = """
            - tapOn: {}
            - runFlow: gone.yaml
            - runFlow: sub.yaml
        """
        val sub = """
            - explode
            - runScript: gone.js
        """

        val problems = load(flow, files = mapOf("sub.yaml" to sub))

        val appId = problems.filter { it.code == APP_ID_MISSING }
        assertThat(appId.map { it.file.fileName.toString() }).containsExactly("flow.yaml")
        assertThat((problems - appId.toSet()).map { it.file.fileName.toString() to it.line })
            .containsExactly("flow.yaml" to 1, "flow.yaml" to 2, "sub.yaml" to 1, "sub.yaml" to 2)
    }

    @Test
    fun `a command that does not decode inside a repeat, a retry or an inline runFlow does not hide the files beside it`() {
        val flow = """
            appId: com.example
            ---
            - repeat:
                times: 1
                commands:
                  - tapOn: {}
                  - runFlow: gone-repeat.yaml
            - retry:
                maxRetries: 1
                commands:
                  - explode
                  - runScript: gone-retry.js
            - runFlow:
                commands:
                  - tapOn: {}
                  - runFlow: gone-inline.yaml
        """

        val problems = load(flow)

        assertThat(problems.map { it.line }).containsExactly(6, 7, 11, 12, 15, 16)
        listOf("gone-repeat.yaml", "gone-retry.js", "gone-inline.yaml").forEach { name ->
            assertWithMessage(name).that(problems.count { name in it.message }).isEqualTo(1)
        }
    }

    @Test
    fun `a file whose anchors expand past the limit is one problem, and not a hang`() {
        // Each level is a list of the level before it, twice over: 25 lines that stand for 2^25 values.
        val levels = (1..24).joinToString("\n") { "  A$it: &a$it [*a${it - 1}, *a${it - 1}]" }
        val flow = "appId: com.example\nenv:\n  A0: &a0 [x, x]\n$levels\n---\n- tapOn: Login"
        val small = "appId: com.example\nenv:\n  A: &a x\n  B: *a\n---\n- tapOn: Login"

        assertThat(load(small)).isEmpty()
        val problem = assertTimeoutPreemptively(Duration.ofSeconds(20)) { theOnly(load(flow)) }

        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.code).isEqualTo(FLOW_INVALID)
    }

    /**
     * Maps cost more to walk than lists, and the library's limit on aliases is for one document, so a file of
     * many documents multiplies what one can stand for. A flow file has one document or two, so this one is
     * refused before any of them is walked.
     */
    @Test
    fun `a file of many documents of maps and aliases is one problem, and not a hang`() {
        val levels = (1..24).joinToString("\n") { "  A$it: &a$it {l: *a${it - 1}, r: *a${it - 1}}" }
        val flow = (1..MANY_DOCUMENTS).joinToString("\n---\n") { "env:\n  A0: &a0 {k: x}\n$levels" }
        val small = "appId: com.example\nenv:\n  A: &a x\n  B: *a\n---\n- tapOn: Login"

        assertThat(load(small)).isEmpty()
        val problem = assertTimeoutPreemptively(NOT_A_HANG) { theOnly(load(flow)) }

        assertThat(problem.file.fileName.toString()).isEqualTo("flow.yaml")
        assertThat(problem.line).isEqualTo(1)
    }

    @Test
    fun `a file nested too deep is one problem, and not a stack overflow`() {
        fun repeats(deep: Int): String = if (deep == 0) "{tapOn: A}" else "{repeat: {times: 1, commands: [${repeats(deep - 1)}]}}"
        val deepest = 5000
        val flow = "appId: com.example\n---\n- tapOn: ${"[".repeat(deepest)}${"]".repeat(deepest)}"

        assertThat(load("appId: com.example\n---\n- ${repeats(deep = 10)}")).isEmpty()
        val problem = theOnly(load(flow))

        assertThat(problem.code).isEqualTo(FLOW_INVALID)
        assertThat(problem.line).isEqualTo(3)
    }

    /**
     * A command inside another is three levels: the command's map, its keys' map and the list of commands. The
     * list of a flow's commands is one, and a tap on a point is three, so 32 commands inside each other round
     * one are exactly 100 lists and maps.
     */
    @Test
    fun `a file 100 lists and maps deep loads, and one level deeper does not`() {
        fun repeats(deep: Int, innermost: String): String =
            if (deep == 0) innermost else "{repeat: {times: 1, commands: [${repeats(deep - 1, innermost)}]}}"
        val atTheLimit = repeats(deep = 32, innermost = "{tapOn: {point: [\"50%\", \"50%\"]}}")
        val oneDeeper = repeats(deep = 33, innermost = "{tapOn: A}")

        assertThat(load("appId: com.example\n---\n- $atTheLimit").map { it.message }).isEmpty()
        val problem = theOnly(load("appId: com.example\n---\n- $oneDeeper"))

        assertThat(problem.line).isEqualTo(3)
    }

    @Test
    fun `an explicit YAML tag gives the value it says, and one that cannot be honoured is a problem that names it`() {
        val honoured = listOf(
            "- assertVisible: {text: A, timeout: !!int 100}",
            "- assertVisible: {text: A, timeout: !!float 100}",
            "- tapOn: {text: A, optional: !!bool true}",
            "- tapOn: !!str Login",
            "- tapOn: !!map {text: A}",
            "- tapOn: !!seq [\"50%\", \"50%\"]",
            "- launchApp: !!null null",
        )
        val refused = mapOf(
            "- tapOn: {text: A, optional: !!bool yes}" to "!!bool",
            "- assertVisible: {text: A, timeout: !!int abc}" to "!!int",
            "- assertVisible: {text: A, timeout: !!float abc}" to "!!float",
            "- tapOn: {text: !!null Login}" to "!!null",
            "- tapOn: !custom Login" to "!custom",
            "- tapOn: !!binary TG9naW4=" to "!!binary",
            "- tapOn: !!set {a, b}" to "!!set",
            "- tapOn: {!custom text: Login}" to "!custom",
        )

        honoured.forEach { written ->
            assertWithMessage(written).that(load("appId: com.example\n---\n$written").map { it.message }).isEmpty()
        }
        // The tag says the value is text, so it is: `abc` is not a number, whatever it is tagged.
        assertSays(theOnly(load("appId: com.example\n---\n- assertVisible: {text: A, timeout: !!str 100x}")).message, "timeout takes a number")
        refused.forEach { (written, tag) ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertWithMessage(written).that(problem.message).contains(tag)
            assertWithMessage(written).that(problem.line).isEqualTo(3)
        }
    }

    /** `1d`, `0x1p3`, ` 5`, `NaN` and `Infinity` are numbers to Java and not to YAML. `1e3` and `1.5` are no `!!int`. */
    @Test
    fun `a tagged number is a number as YAML writes one, and not as Java reads one`() {
        val timeout = { written: String -> "appId: com.example\n---\n- assertVisible: {text: A, timeout: $written}" }
        val honoured = listOf("!!int 100", "!!int -0", "!!float 100", "!!float 1e3", "!!float 5.", "!!float 100.0")
        val refused = mapOf(
            "!!float 1d" to "!!float",
            "!!float 0x1p3" to "!!float",
            "!!float NaN" to "!!float",
            "!!float Infinity" to "!!float",
            "!!int ' 5'" to "!!int",
            "!!int 1e3" to "!!int",
            "!!int 1.5" to "!!int",
        )

        val problems = { written: String -> load(timeout(written)).map { it.message } }
        val notHonoured = honoured.associateWith(problems).filterValues { it.isNotEmpty() }
        val notRefused = refused.filter { (written, tag) -> problems(written).singleOrNull()?.contains(tag) != true }

        assertThat(notHonoured).isEmpty()
        assertThat(notRefused).isEmpty()
        assertThat(theOnly(load(timeout("!!float 1d"))).line).isEqualTo(3)
    }

    /**
     * The first list is what the syntax doc's "Every command, before and after" adds or changes. The second is
     * every command of 2.x that the doc does not mention, which its "Commands that don't change" keeps as it is.
     */
    @Test
    fun `every command of the syntax that the spike has not built says not built yet, and only a name in neither list is unknown`() {
        val addedOrChanged = listOf(
            "doubleTapOn", "longPressOn", "eraseText", "copyTextFrom", "assertNotVisible", "wait", "swipe", "drag",
            "swipeUntilVisible", "clearState", "clearKeychain", "setPermissions", "addFile", "addMedia", "travel", "setLocation",
        )
        val unchanged = listOf(
            "back", "pressKey", "hideKeyboard", "pasteText", "setClipboard", "openLink", "stopApp", "killApp", "evalScript",
            "assertTrue", "assertScreenshot", "assertWithAI", "assertNoDefectsWithAI", "extractTextWithAI",
            "inputRandomText", "inputRandomNumber", "inputRandomEmail", "inputRandomPersonName", "inputRandomCityName",
            "inputRandomCountryName", "inputRandomColorName", "setOrientation", "startRecording", "stopRecording",
            "setAirplaneMode", "toggleAirplaneMode", "setDarkMode", "toggleDarkMode", "assertDarkMode", "assertLightMode", "action",
        )

        (addedOrChanged + unchanged).forEach { command ->
            val problem = theOnly(load("appId: com.example\n---\n- $command"))

            assertWithMessage(command).that(problem.code).isEqualTo(COMMAND_NOT_BUILT)
            assertSays(problem.message, command)
            assertSays(problem.message, "not built yet")
            assertThat(problem.line).isEqualTo(3)
        }
        listOf("explode", "tapon", "Back", "pressKeys").forEach { command ->
            val problem = theOnly(load("appId: com.example\n---\n- $command"))

            assertWithMessage(command).that(problem.code).isEqualTo(COMMAND_UNKNOWN)
        }
    }

    @Test
    fun `every key of launchApp and of tapOn that the spike has not built says not built yet`() {
        val notBuilt = mapOf(
            "launchApp" to listOf("clearState", "clearKeychain", "permissions", "arguments", "stopApp"),
            "tapOn" to listOf("repeat"),
        )

        notBuilt.forEach { (command, keys) ->
            keys.forEach { key ->
                val main = if (command == "tapOn") "text: A, " else ""
                val problem = theOnly(load("appId: com.example\n---\n- $command: {$main$key: 1}"))

                assertWithMessage("$command.$key").that(problem.code).isEqualTo(KEY_NOT_BUILT)
                assertSays(problem.message, key)
                assertSays(problem.message, "not built yet")
            }
        }
    }

    @Test
    fun `a selector key that is not built, or is removed, says so beside a point too`() {
        val beside =
            mapOf("below: Header" to "not built yet", "index: 1" to "not built yet", "checked: true" to "removed")

        beside.forEach { (key, says) ->
            val problems = load("appId: com.example\n---\n- tapOn: {point: [\"50%\", \"50%\"], $key}")

            assertWithMessage(key).that(problems).hasSize(1)
            assertSays(problems.single().message, key.substringBefore(":"))
            assertSays(problems.single().message, says)
        }
    }

    @Test
    fun `a list where a command or an element takes none says so`() {
        val lists = mapOf(
            "- inputText: [a]" to "inputText",
            "- assertVisible: [\"50%\", \"50%\"]" to "assertVisible",
            "- runFlow: {when: {visible: [a, b]}, commands: [{tapOn: A}]}" to "visible",
        )

        assertThat(load("appId: com.example\n---\n- tapOn: [\"50%\", \"50%\"]")).isEmpty()
        lists.forEach { (written, owner) ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertSays(problem.message, owner)
            assertSays(problem.message, "not a list")
            assertWithMessage(written).that(problem.line).isEqualTo(3)
        }
    }

    /** What each of these gives the device is held where the flow is executed. Here, only that they load. */
    @Test
    fun `text and booleans written every way the syntax allows load`() {
        val flow = listOf(
            "appId: com.\${X}",
            "---",
            "- inputText: 007",
            "- inputText: true",
            "- inputText: \"costs \${5\"",
            "- launchApp",
            "- launchApp:",
            "- launchApp: com.\${X}",
            "- tapOn: {text: A, optional: \"true\", stable: \"false\"}",
        ).joinToString("\n")

        assertThat(load(flow)).isEmpty()
    }

    @Test
    fun `a list item that is not one command says what a command is`() {
        val items = listOf("- [tapOn, Login]", "- {}", "- tapOn: Login\n  optional: true")

        items.forEach { item ->
            val problem = theOnly(load("appId: com.example\n---\n$item"))

            assertWithMessage(item).that(problem.code).isEqualTo(FLOW_INVALID)
            assertWithMessage(item).that(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `a key a condition does not have is rejected`() {
        val conditions = listOf(
            "- runFlow: {when: {colour: red, visible: A}, commands: [{tapOn: A}]}",
            "- repeat: {while: {colour: red, visible: A}, commands: [{tapOn: A}]}",
            "- runFlow: {when: {visible: {text: A, colour: red}}, commands: [{tapOn: A}]}",
        )

        conditions.forEach { written ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertSays(problem.message, "colour")
            assertWithMessage(written).that(problem.line).isEqualTo(3)
        }
    }

    @Test
    fun `platform under a condition says not built yet`() {
        val problem =
            theOnly(load("appId: com.example\n---\n- runFlow: {when: {platform: android}, commands: [{tapOn: A}]}"))

        assertThat(problem.code).isEqualTo(KEY_NOT_BUILT)
        assertSays(problem.message, "platform")
        assertSays(problem.message, "not built yet")
    }

    @Test
    fun `a script in a value that is not text has to be the whole value`() {
        val values = mapOf(
            "- tapOn: {text: A, timeout: \"\${A}\${B}\"}" to "timeout",
            "- tapOn: {text: A, optional: \"not \${X}\"}" to "optional",
            "- repeat: {times: \"\${N} times\", commands: [{tapOn: A}]}" to "times",
        )

        assertThat(load("appId: com.example\n---\n- tapOn: {text: \"\${A}\${B}\", timeout: \"\${A}\"}")).isEmpty()
        values.forEach { (written, key) ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertSays(problem.message, key)
            assertSays(problem.message, "the whole value")
            assertWithMessage(written).that(problem.line).isEqualTo(3)
        }
    }

    /**
     * A script ends at the brace that closes it. The braces it opens itself are counted, and a brace inside a
     * JavaScript string is not one: the string is read to its end, escapes included, and a `${` inside a
     * template literal opens code of its own. Each script is the whole value of a `timeout`, which loads only
     * when the script is read as one.
     */
    @Test
    fun `a script ends at the brace that closes it, and a brace inside a JavaScript string does not count`() {
        val timeout = { script: String -> "appId: com.example\n---\n- tapOn: {text: A, timeout: '\${${script.replace("'", "''")}}'}" }
        val oneScript = listOf(
            " ({a: 1}).a ",
            "\"}\"",
            "\"{\"",
            "'}'",
            "'{'",
            "`}`",
            "`{`",
            "s.replace(\"{\", \"\")",
            "\"\\\"}\"",
            "'\\'{'",
            "`\\`}`",
            "\"\\\\\"",
            "`a\${ {b: \"}\"}.b }c}`",
            "`\${`\${\"}\"}{`}}`",
        )

        val problems = { script: String -> load(timeout(script)).map { it.message } }
        val notOneScript = oneScript.associateWith(problems).filterValues { it.isNotEmpty() }

        assertThat(notOneScript).isEmpty()
        assertSays(theOnly(load(timeout("\"}\"}"))).message, "the whole value")
        assertThat(theOnly(load(timeout("\"}"))).code).isEqualTo(VALUE_INVALID)
    }

    /**
     * A script is read as a program, as the engine evaluates it, so a `{` that starts one opens a block and not
     * an object. In brackets the same object is a value.
     */
    @Test
    fun `an object literal written bare at the start of a script is a load diagnostic that names the script`() {
        val timeout = { script: String -> "appId: com.example\n---\n- tapOn: {text: A, timeout: '\${$script}'}" }

        val problem = theOnly(load(timeout(" {a: 1}.a ")))

        assertThat(problem.line).isEqualTo(3)
        assertSays(problem.message, "{a: 1}.a")
        assertThat(load(timeout(" ({a: 1}).a "))).isEmpty()
    }

    @Test
    fun `a value with 50,000 scripts in it loads`() {
        val scripts = "\${A}".repeat(50_000)

        assertThat(load("appId: com.example\n---\n- inputText: \"Total \${A} of \${B}\"")).isEmpty()
        assertThat(load("appId: com.example\n---\n- inputText: \"$scripts\"")).isEmpty()
    }

    @Test
    fun `a value of the wrong kind has the code value_invalid, and any other mistake in a flow has flow_invalid`() {
        val codes = mapOf(
            "- tapOn: {text: A, timeout: soon}" to VALUE_INVALID,
            "- tapOn: {text: A, optional: 1}" to VALUE_INVALID,
            "- launchApp: \"\"" to VALUE_INVALID,
            "- tapOn: {text: A, colour: red}" to FLOW_INVALID,
            "- tapOn: {}" to FLOW_INVALID,
            "- tapOn: {text: A, checked: true}" to FLOW_INVALID,
            "- [a]" to FLOW_INVALID,
        )

        codes.forEach { (written, code) ->
            assertWithMessage(written).that(theOnly(load("appId: com.example\n---\n$written")).code).isEqualTo(code)
        }
    }

    /** A number or a boolean written for a text key is the text the flow writes. Nothing written is no text. */
    @Test
    fun `a text key written null or left empty has no text`() {
        val notText = listOf("- inputText: {text: null}", "- inputText: {text: }", "- tapOn: {text: null}")
        val notWritten = listOf("- inputText: null", "- inputText:", "- inputText: {}")

        assertThat(load("appId: com.example\n---\n- inputText: {text: true}\n- inputText: {text: 1.50}\n- inputText: \"null\"")).isEmpty()
        notText.forEach { written ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertWithMessage(written).that(problem.code).isEqualTo(VALUE_INVALID)
            assertSays(problem.message, "text")
            assertSays(problem.message, "takes text")
        }
        notWritten.forEach { written ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertWithMessage(written).that(problem.code).isEqualTo(FLOW_INVALID)
            assertSays(problem.message, "needs text")
        }
    }

    @Test
    fun `a header name, a tag or an env value that is not one value is a problem on its line`() {
        val headers = mapOf(
            "name: [a, b]" to "name",
            "name: {a: b}" to "name",
            "tags: smoke" to "tags",
            "tags: [smoke, {a: b}]" to "tags",
            "tags: [smoke, [a]]" to "tags",
            "env: {USER: [a, b]}" to "USER",
            "env: {USER: {a: b}}" to "USER",
            "env: [a]" to "env",
        )

        assertThat(load("appId: com.example\nname: Login\ntags: [smoke, 1]\nenv: {USER: a, N: 1}\n---\n- tapOn: A")).isEmpty()
        headers.forEach { (written, names) ->
            val problem = theOnly(load("appId: com.example\n$written\n---\n- tapOn: A"))

            assertSays(problem.message, names)
            assertWithMessage(written).that(problem.line).isEqualTo(2)
        }
    }

    /** YAML's own schema has them as numbers. No key takes one, so a flow that writes one means the text. */
    @Test
    fun `inf and nan are text, and not a number any key takes`() {
        assertThat(load("appId: com.example\n---\n- inputText: .inf\n- inputText: -.inf\n- inputText: .nan")).isEmpty()

        val problem = theOnly(load("appId: com.example\n---\n- tapOn: {text: A, timeout: .inf}"))

        assertThat(problem.code).isEqualTo(VALUE_INVALID)
        assertSays(problem.message, "timeout")
    }

    /**
     * A value with no quotes is typed by YAML 1.2's JSON schema and by nothing wider: only `true`, `false`,
     * `null` and a JSON number are typed. What YAML 1.1 or the core schema would type is text here.
     */
    @Test
    fun `a value with no quotes is typed as YAML 1_2's JSON schema types it`() {
        val loads = listOf(
            "- tapOn: {text: A, optional: true}",
            "- tapOn: {text: A, timeout: 1e3}",
            "- tapOn: {text: A, timeout: 5.}",
            "- inputText: ~",
            "- inputText: {text: Null}",
        )
        val isText = mapOf(
            "- tapOn: {text: A, optional: True}" to "optional",
            "- tapOn: {text: A, optional: TRUE}" to "optional",
            "- tapOn: {text: A, optional: yes}" to "optional",
            "- tapOn: {text: A, timeout: 0x1F}" to "timeout",
            "- tapOn: {text: A, timeout: +5}" to "timeout",
            "- tapOn: {text: A, timeout: 1_000}" to "timeout",
            "- tapOn: {text: A, timeout: .5}" to "timeout",
            "- tapOn: {text: A, timeout: \"1e3\"}" to "timeout",
        )
        val notYaml = listOf("- inputText: \${a ? b : c}", "- tapOn: {text: \${A}}", "- inputText: \"\\\${X}\"")

        loads.forEach { written -> assertWithMessage(written).that(load("appId: com.example\n---\n$written")).isEmpty() }
        isText.forEach { (written, key) ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertWithMessage(written).that(problem.code).isEqualTo(VALUE_INVALID)
            assertSays(problem.message, key)
        }
        notYaml.forEach { written ->
            val problem = theOnly(load("appId: com.example\n---\n$written"))

            assertWithMessage(written).that(problem.line).isEqualTo(3)
            assertWithMessage(written).that(problem.code).isEqualTo(FLOW_INVALID)
        }
    }

    @Test
    fun `a YAML error the library gives no place for is a problem on line 1`() {
        val bell = "\u0007"

        val problem = theOnly(load("appId: com.example\n---\n- tapOn: Log${bell}in"))

        assertThat(problem.code).isEqualTo(FLOW_INVALID)
        assertThat(problem.line).isEqualTo(1)
        assertThat(problem.column).isNull()
    }

    @Test
    fun `a saved flow file that is not there is one problem`() {
        val notThere = { given: FlowFile -> FlowFile(given.workspaceRoot.resolve("absent.yaml"), given.workspaceRoot) }

        val problem = theOnly(load("- tapOn: Not the flow", flowFile = notThere))

        assertThat(problem.code).isEqualTo(FLOW_INVALID)
        assertThat(problem.file.fileName.toString()).isEqualTo("absent.yaml")
        assertThat(problem.line).isEqualTo(1)
    }

    @Test
    fun `a file named in a hook, an inline runFlow, a repeat or a retry is found like any other`() {
        val flow = listOf(
            "appId: com.example",
            "onFlowStart:",
            "  - runFlow: start.yaml",
            "onFlowComplete:",
            "  - runScript: end.js",
            "---",
            "- runFlow: {commands: [{runFlow: inline.yaml}]}",
            "- repeat: {times: 1, commands: [{runScript: repeat.js}]}",
            "- retry: {maxRetries: 1, commands: [{runFlow: retry.yaml}]}",
        ).joinToString("\n")
        val names = listOf("start.yaml", "end.js", "inline.yaml", "repeat.js", "retry.yaml")
        val files = names.associateWith { if (it.endsWith(".js")) "// nothing" else "- tapOn: A" }

        assertThat(load(flow, files)).isEmpty()
        val problems = load(flow)

        assertThat(problems.map { it.line }).containsExactly(3, 5, 7, 8, 9)
        names.forEach { name -> assertThat(problems.count { name in it.message }).isEqualTo(1) }
    }

    /**
     * The problems of the flow `flow.yaml` among [files], when each file of [unreadable] is there and holds bytes
     * that are not text.
     */
    private fun loadWithout(files: Map<String, String>, unreadable: List<String>): List<Diagnostic> = inWorkspace(files) { root ->
        unreadable.forEach { Files.write(root.resolve(it), NOT_TEXT) }
        try {
            Maestro3FlowExecutor().readFlow(FlowFile(root.resolve("flow.yaml"), root))
            emptyList()
        } catch (invalid: InvalidFlowException) {
            invalid.diagnostics
        }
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

    private companion object {
        /** Far longer than refusing the file takes, and far shorter than walking what its aliases stand for. */
        val NOT_A_HANG: Duration = Duration.ofSeconds(20)

        const val MANY_DOCUMENTS = 40

        /** Bytes that are not UTF-8, so a file of them is there and cannot be read as text. */
        val NOT_TEXT = byteArrayOf(0xC3.toByte(), 0x28, 0xFF.toByte(), 0xFE.toByte())
    }
}
