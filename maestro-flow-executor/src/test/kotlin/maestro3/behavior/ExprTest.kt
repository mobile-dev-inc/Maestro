package maestro.flowexecutor.maestro3.behavior

import com.google.common.truth.Truth.assertThat
import dev.mobile.devicecore.prototype.api.AppId
import maestro.flowexecutor.contract.ExpectationFailed
import maestro.flowexecutor.contract.FailureCodes.INTERNAL_ERROR
import maestro.flowexecutor.contract.FailureCodes.SCRIPT_THREW
import maestro.flowexecutor.contract.FlowInvalid
import maestro.flowexecutor.contract.FlowStarted
import maestro.flowexecutor.contract.InternalError
import maestro.flowexecutor.contract.ScriptFailed
import maestro.flowexecutor.contract.StepFinished
import maestro.flowexecutor.contract.StepOutcome
import maestro.flowexecutor.contract.StepStarted
import maestro.flowexecutor.contract.Verdict
import maestro.flowexecutor.maestro3.behavior.Ended.Failed
import maestro.flowexecutor.maestro3.behavior.Ended.Passed
import maestro.flowexecutor.maestro3.behavior.Ended.Warned
import maestro.flowexecutor.maestro3.commands.AssertVisibleStep
import maestro.flowexecutor.maestro3.commands.InputTextStep
import maestro.flowexecutor.maestro3.commands.LaunchAppStep
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
import maestro.flowexecutor.maestro3.commands.Maestro3FailureCodes.VALUE_INVALID
import maestro.flowexecutor.maestro3.commands.ScriptOutcome
import maestro.flowexecutor.maestro3.commands.ScriptScope
import maestro.flowexecutor.maestro3.commands.Scripts
import maestro.flowexecutor.maestro3.commands.TapAtPointStep
import maestro.flowexecutor.maestro3.commands.TapOnStep
import maestro.flowexecutor.maestro3.commands.element
import maestro.flowexecutor.maestro3.commands.point
import org.junit.jupiter.api.Test

/** What a `${...}` in a value gives its field: the typed value, or a failure that says which key. */
class ExprTest {

    @Test
    fun `a timeout from a script reaches the step as a number`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                text: Done
                timeout: ${'$'}{3 * 3000}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(AssertVisibleStep(element(text = "Done", timeoutMs = 9000)))
    }

    @Test
    fun `an unset variable gives nothing, and a number field says so`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                text: Done
                timeout: ${'$'}{T}
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        val finished = execution.events.filterIsInstance<StepFinished>()
        assertThat(finished).hasSize(1)
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to VALUE_INVALID)
        assertThat(finished.single().failure).isInstanceOf(FlowInvalid::class.java)
        // The key, what it takes and the script, ignoring case and backticks: no document gives the sentence.
        val message = finished.single().failure?.message.orEmpty().replace("`", "").lowercase()
        assertThat(message).contains("timeout")
        assertThat(message).contains("a number")
        assertThat(message).contains("\${t}")
        assertThat(device.steps).isEmpty()
    }

    @Test
    fun `an unset variable can be defaulted`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{NAME || "guest"}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("guest"))
    }

    @Test
    fun `a missing property types nothing`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{output.nmae}
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("inputText")
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to VALUE_INVALID)
        assertThat(device.steps).isEmpty()
    }

    /** Neither is text, and neither becomes the word for it: `null` and `[object Object]` are never typed. */
    @Test
    fun `a script that gives null or an object types nothing`() {
        listOf("null", "output").forEach { script ->
            val flow = """
                appId: com.example
                ---
                - inputText: ${'$'}{$script}
            """
            val device = FakeDevice()

            val execution = execute(flow, device)

            assertThat(execution.events.filterIsInstance<StepStarted>().map { it.name }).containsExactly("inputText")
            assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to VALUE_INVALID)
            assertThat(device.steps).isEmpty()
        }
    }

    @Test
    fun `a script that throws is a script failure`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{missing.name}
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        val finished = execution.events.filterIsInstance<StepFinished>()
        assertThat(finished).hasSize(1)
        assertThat(execution.steps.map { it.outcome to it.failureCode }).containsExactly(Failed to SCRIPT_THREW)
        assertThat(finished.single().failure).isInstanceOf(ScriptFailed::class.java)
        assertThat(device.steps).isEmpty()
    }

    @Test
    fun `an evaluation failure starts the step as written and finishes it at once`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{missing.name}
        """

        val execution = execute(flow, FakeDevice())

        val started = execution.events.filterIsInstance<StepStarted>()
        assertThat(started).hasSize(1)
        assertThat(started.single().description).isEqualTo("inputText \${missing.name}")
        val next = execution.events.getOrNull(execution.events.indexOf(started.single()) + 1)
        assertThat(next).isInstanceOf(StepFinished::class.java)
        next as StepFinished
        assertThat(next.stepId).isEqualTo(started.single().stepId)
        assertThat(next.failure).isNotNull()
    }

    @Test
    fun `a step's description has its values filled in`() {
        val flow = """
            appId: com.example
            ---
            - inputText: "user ${'$'}{N}"
        """
        val device = FakeDevice()

        val execution = execute(flow, device, env = mapOf("N" to "7"))

        assertThat(execution.steps).containsExactly(StepSummary("""inputText "user 7"""", Passed))
        assertThat(device.steps).containsExactly(InputTextStep("user 7"))
    }

    @Test
    fun `a number is accepted where text is wanted`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{1 + 1}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("2"))
    }

    /** Only what a script gives goes through the conversion table. What a flow writes for text is that text. */
    @Test
    fun `a number or a boolean written for text is typed as it is written`() {
        val flow = """
            appId: com.example
            ---
            - inputText: 007
            - inputText: 1.50
            - inputText: true
            - inputText: 1e3
            - launchApp: 1.50
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(
            InputTextStep("007"),
            InputTextStep("1.50"),
            InputTextStep("true"),
            InputTextStep("1e3"),
            LaunchAppStep(AppId("1.50")),
        ).inOrder()
    }

    @Test
    fun `a script that is never closed is typed as the text it is`() {
        val flow = """
            appId: com.example
            ---
            - inputText: "costs ${'$'}{5"
            - inputText: "${'$'}{A} and ${'$'}{B"
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("A" to "one"))

        assertThat(device.steps).containsExactly(InputTextStep("costs ${'$'}{5"), InputTextStep("one and ${'$'}{B")).inOrder()
    }

    @Test
    fun `a quoted true or false is a boolean`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                text: A
                optional: "true"
                stable: "false"
        """
        val notStable = TapOnStep(element(text = "A", stable = false))
        val device =
            FakeDevice(notStable to StepOutcome.Failed(ExpectationFailed(ELEMENT_NOT_FOUND, "no element matched")))

        val execution = execute(flow, device)

        assertThat(device.steps).containsExactly(notStable)
        assertThat(execution.steps.map { it.outcome }).containsExactly(Warned)
    }

    @Test
    fun `text that is a number is accepted where a number is wanted`() {
        val flow = """
            appId: com.example
            ---
            - assertVisible:
                text: Done
                timeout: ${'$'}{T}
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("T" to "9000"))

        assertThat(device.steps).containsExactly(AssertVisibleStep(element(text = "Done", timeoutMs = 9000)))
    }

    @Test
    fun `a point from a script`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                point: ${'$'}{["50%", "25%"]}
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(TapAtPointStep(point(50.0, 25.0)))
    }

    @Test
    fun `a selector key from a script`() {
        val flow = """
            appId: com.example
            ---
            - tapOn:
                id: ${'$'}{ID}
        """
        val device = FakeDevice()

        execute(flow, device, env = mapOf("ID" to "row"))

        assertThat(device.steps).containsExactly(TapOnStep(element(id = "row")))
    }

    @Test
    fun `FlowStarted carries the evaluated app id`() {
        val flow = """
            appId: ${'$'}{APP}
            ---
            - launchApp
        """
        val device = FakeDevice()

        val execution = execute(flow, device, env = mapOf("APP" to "com.x"))

        assertThat(execution.events.filterIsInstance<FlowStarted>().map { it.appId }).containsExactly("com.x")
        assertThat(device.steps).containsExactly(LaunchAppStep(AppId("com.x")))
    }

    /** `execute` loads the flow as `readFlow` does, so a script that does not parse is found before anything starts. */
    @Test
    fun `a script that is not JavaScript stops the flow before it starts`() {
        val flow = """
            appId: com.example
            ---
            - tapOn: A
            - inputText: ${'$'}{1 +}
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        assertThat(execution.verdict).isEqualTo(Verdict.Failed)
        val failure = execution.failure as? FlowInvalid
        assertThat(failure?.diagnostics.orEmpty().map { it.line }).containsExactly(4)
        assertThat(failure?.diagnostics.orEmpty().single().message).contains("1 +")
        assertThat(execution.events.filterIsInstance<FlowStarted>()).isEmpty()
        assertThat(execution.events.filterIsInstance<StepStarted>()).isEmpty()
        assertThat(device.steps).isEmpty()
    }

    /** Each script inside text goes through the conversion table by itself: the word `undefined` is never typed. */
    @Test
    fun `a script inside text that gives nothing types nothing`() {
        val flow = """
            appId: com.example
            ---
            - inputText: "user ${'$'}{N}"
        """
        val device = FakeDevice()

        val execution = execute(flow, device)

        val finished = execution.events.filterIsInstance<StepFinished>()
        assertThat(execution.steps).containsExactly(StepSummary("inputText \"user \${N}\"", Failed, VALUE_INVALID))
        assertThat(finished.single().failure).isInstanceOf(FlowInvalid::class.java)
        val message = finished.single().failure?.message.orEmpty().replace("`", "").lowercase()
        assertThat(message).contains("text")
        assertThat(message).contains("\${n}")
        assertThat(device.steps).isEmpty()
    }

    @Test
    fun `a number from a script inside text is written out as text`() {
        val flow = """
            appId: com.example
            ---
            - inputText: "total ${'$'}{1 + 1} of ${'$'}{0.5 * 5}"
        """
        val device = FakeDevice()

        execute(flow, device)

        assertThat(device.steps).containsExactly(InputTextStep("total 2 of 2.5"))
    }

    /** The script did not throw: the engine did. That is not the flow's failure, and it is still the step's. */
    @Test
    fun `a throw from the script engine that is not the script's fails the step as an internal error`() {
        val flow = """
            appId: com.example
            ---
            - inputText: ${'$'}{NAME}
            - tapOn: After
        """
        val device = FakeDevice()

        val execution = execute(flow, device, ports = { it.copy(scripts = ScriptsThatThrow(it.scripts)) })

        assertThat(execution.steps).containsExactly(StepSummary("inputText \${NAME}", Failed, INTERNAL_ERROR))
        assertThat(execution.failure).isInstanceOf(InternalError::class.java)
        assertThat(execution.verdict).isEqualTo(Verdict.Errored)
        assertThat(device.steps).isEmpty()
    }

    /** `text` is evaluated before `optional`, so its script has printed by the time the script of `optional` throws. */
    @Test
    fun `what a step's scripts printed before a later key failed is on its consoleOutput`() {
        val flow = """
            appId: com.example
            ---
            - inputText:
                text: ${'$'}{console.log("printed"), "a"}
                optional: ${'$'}{null.x}
        """

        val execution = execute(flow)

        val finished = execution.events.filterIsInstance<StepFinished>().single()
        assertThat((finished.outcome as StepOutcome.Failed).failure.code).isEqualTo(SCRIPT_THREW)
        assertThat(finished.consoleOutput).containsExactly("printed")
    }

    @Test
    fun `what a script in text printed before a later script in it failed is on the step's consoleOutput`() {
        val flow = """
            appId: com.example
            ---
            - inputText: '${'$'}{console.log("printed"), "a"} and ${'$'}{null.x}'
        """

        val execution = execute(flow)

        val finished = execution.events.filterIsInstance<StepFinished>().single()
        assertThat((finished.outcome as StepOutcome.Failed).failure.code).isEqualTo(SCRIPT_THREW)
        assertThat(finished.consoleOutput).containsExactly("printed")
    }

    @Test
    fun `what a value of an env printed before a later value failed is on the step's consoleOutput`() {
        val flow = """
            appId: com.example
            ---
            - runFlow:
                env:
                  A: ${'$'}{console.log("printed"), "a"}
                  B: ${'$'}{null.x}
                commands:
                  - tapOn: A
        """

        val execution = execute(flow)

        val finished = execution.events.filterIsInstance<StepFinished>().single()
        assertThat((finished.outcome as StepOutcome.Failed).failure.code).isEqualTo(SCRIPT_THREW)
        assertThat(finished.consoleOutput).containsExactly("printed")
    }

    /** The script engine it is given, except that evaluating a value throws what no script threw. */
    private class ScriptsThatThrow(real: Scripts) : Scripts by real {
        override fun evaluate(source: String, scope: ScriptScope): ScriptOutcome = error("the engine broke")
    }
}
