package maestro.flowexecutor.architecture

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

/**
 * Shows each rule in [SourceRules] refusing a snippet it has to refuse and accepting one it has to accept.
 * `ImportRulesTest` then runs the same rules over the real sources.
 */
class SourceRulesTest {

    // ---- imports

    @Test
    fun `every component folder has an import rule`() {
        assertThat(SourceRules.MAESTRO3_FOLDERS.keys).containsExactlyElementsIn(FOLDERS)
    }

    @Test
    fun `loader importing Graal is refused`() {
        val file = source(
            "maestro3/loader/Decode.kt",
            """
            package $M3.loader

            import kotlin.collections.ArrayDeque
            import java.nio.file.Path
            import kotlinx.coroutines.delay
            import $CONTRACT.Diagnostic
            import $M3.loader.YamlTree
            import $M3.commands.Flow
            import org.snakeyaml.engine.v2.api.Load
            import org.graalvm.polyglot.Context
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/loader/Decode.kt imports org.graalvm.polyglot.Context")
    }

    @Test
    fun `interpreter importing the YAML library is refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            import $M3.commands.Flow
            import maestro.utils.artifacts.ArtifactKind
            import org.snakeyaml.engine.v2.api.Load
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/interpreter/Lifecycle.kt imports org.snakeyaml.engine.v2.api.Load")
    }

    @Test
    fun `commands importing device-core's Device is refused`() {
        val file = source(
            "maestro3/commands/DeviceSteps.kt",
            """
            import $DEVICE_CORE.Selector
            import $DEVICE_CORE.Selector.Text
            import $DEVICE_CORE.ScreenPoint
            import $DEVICE_CORE.withState
            import $DEVICE_CORE.Device
            import $DEVICE_CORE.*
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/commands/DeviceSteps.kt imports $DEVICE_CORE.Device",
            "maestro3/commands/DeviceSteps.kt imports $DEVICE_CORE.*",
        )
    }

    @Test
    fun `interpreter importing device-core's Screen is refused`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $DEVICE_CORE.SelectorWithState
            import $DEVICE_CORE.Screen
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/interpreter/ExecuteStep.kt imports $DEVICE_CORE.Screen")
    }

    @Test
    fun `script-engine may import Scope from commands and not FlowCommand`() {
        val file = source(
            "maestro3/script-engine/GraalScripts.kt",
            """
            import org.graalvm.polyglot.Context
            import okhttp3.OkHttpClient
            import okio.Buffer
            import $M3.scriptengine.JsApi
            import $M3.commands.Scope
            import $M3.commands.ScriptValue
            import $M3.commands.DevicePlatform
            import $M3.commands.Maestro3FailureCodes
            import $M3.commands.FlowCommand
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/script-engine/GraalScripts.kt imports $M3.commands.FlowCommand")
    }

    @Test
    fun `script-engine may import ScriptScope from commands and not Scope`() {
        val file = source(
            "maestro3/script-engine/GraalScripts.kt",
            """
            import $M3.commands.ScriptScope
            import $M3.commands.Scope
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/script-engine/GraalScripts.kt imports $M3.commands.Scope")
    }

    @Test
    fun `device-adapter importing ArtifactKind is refused`() {
        val file = source(
            "maestro3/device-adapter/DeviceCoreAdapter.kt",
            """
            import $DEVICE_CORE.Device
            import dev.mobile.devicecore.prototype.api.adaptors.android.AndroidDeviceProvider
            import com.fasterxml.jackson.databind.ObjectMapper
            import $M3.commands.TapOnStep
            import $M3.interpreter.StepDevice
            import $M3.interpreter.Performed
            import $M3.interpreter.Lifecycle
            import maestro.utils.artifacts.ArtifactKind
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.interpreter.Lifecycle",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports maestro.utils.artifacts.ArtifactKind",
        )
    }

    @Test
    fun `executor may import every maestro3 folder and maestro-utils`() {
        val file = source(
            "maestro3/executor/FlowExecution.kt",
            """
            import $M3.deviceadapter.DeviceCoreAdapter
            import $M3.scriptengine.GraalScripts
            import $M3.loader.Loader
            import maestro.utils.TempFileHandler
            import com.fasterxml.jackson.databind.ObjectMapper
            import $DEVICE_CORE.Device
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/executor/FlowExecution.kt imports $DEVICE_CORE.Device")
    }

    @Test
    fun `device-adapter may import a step and the failure codes from commands, and not a flow, a scope or a script`() {
        val file = source(
            "maestro3/device-adapter/DeviceCoreAdapter.kt",
            """
            import $M3.commands.DeviceStep
            import $M3.commands.TapOnStep
            import $M3.commands.LaunchAppStep
            import $M3.commands.Maestro3FailureCodes
            import $M3.commands.Maestro3FailureCodes.ELEMENT_NOT_FOUND
            import $M3.commands.Scope
            import $M3.commands.Flow
            import $M3.commands.FlowCommand
            import $M3.commands.TapOnCommand
            import $M3.commands.Scripts
            import $M3.commands.Expr
            import $M3.commands.*
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.Scope",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.Flow",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.FlowCommand",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.TapOnCommand",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.Scripts",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.Expr",
            "maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.commands.*",
        )
    }

    @Test
    fun `loader may import the syntax check and not Scripts, ScriptOutcome, Scope or the evaluator`() {
        val file = source(
            "maestro3/loader/Decode.kt",
            """
            package $M3.loader

            import $M3.commands.ScriptSyntax
            import $M3.commands.Literal
            import $M3.commands.TapOnCommand
            import $M3.commands.Scripts
            import $M3.commands.ScriptOutcome
            import $M3.commands.Scope
            import $M3.commands.Evaluator
            import $M3.commands.evaluate
            import $M3.commands.*

            fun run(scripts: $M3.commands.Scripts) = scripts.evaluate("1")
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/loader/Decode.kt imports $M3.commands.Scripts ($LOADER_WHY)",
            "maestro3/loader/Decode.kt imports $M3.commands.ScriptOutcome ($LOADER_WHY)",
            "maestro3/loader/Decode.kt imports $M3.commands.Scope ($LOADER_WHY)",
            "maestro3/loader/Decode.kt imports $M3.commands.Evaluator ($LOADER_WHY)",
            "maestro3/loader/Decode.kt imports $M3.commands.evaluate ($LOADER_WHY)",
            "maestro3/loader/Decode.kt imports $M3.commands.* ($LOADER_WHY)",
            "maestro3/loader/Decode.kt names $M3.commands.Scripts on line 13 ($LOADER_WHY)",
        )
    }

    @Test
    fun `the artifact writer may not import the loader or FlowFile`() {
        val file = source(
            "maestro3/executor/ArtifactWriter.kt",
            """
            import $M3.interpreter.ArtifactSink
            import $CONTRACT.ArtifactWritten
            import maestro.utils.artifacts.ArtifactCollector
            import $M3.loader.WorkspaceFiles
            import $CONTRACT.FlowFile
            import $CONTRACT.*
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/executor/ArtifactWriter.kt imports $M3.loader.WorkspaceFiles ($WRITER_WHY)",
            "maestro3/executor/ArtifactWriter.kt imports $CONTRACT.FlowFile ($WRITER_WHY)",
            "maestro3/executor/ArtifactWriter.kt imports $CONTRACT.* ($WRITER_WHY)",
        )
    }

    @Test
    fun `a shipped listener may import the interpreter's ports and not the loader, a command or the rest of the interpreter`() {
        val file = source(
            "maestro3/executor/EvidenceCaptureListener.kt",
            """
            import $CONTRACT.FlowListener
            import $M3.interpreter.ScreenCapture
            import $M3.interpreter.ArtifactSink
            import $M3.interpreter.StepEvidenceListener
            import $M3.interpreter.StepEvidence
            import $M3.executor.ExecutionLog
            import $M3.commands.Maestro3FailureCodes
            import $M3.loader.Loader
            import $M3.commands.FlowCommand
            import $M3.commands.RunFlowCommand
            import $M3.commands.Flow
            import $M3.commands.*
            import $M3.interpreter.Interpreter
            import $M3.interpreter.*
            import $M3.deviceadapter.DeviceCoreAdapter
            import $M3.scriptengine.GraalScripts
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.loader.Loader ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.commands.FlowCommand ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.commands.RunFlowCommand ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.commands.Flow ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.commands.* ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.interpreter.Interpreter ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.interpreter.* ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.deviceadapter.DeviceCoreAdapter ($LISTENER_WHY)",
            "maestro3/executor/EvidenceCaptureListener.kt imports $M3.scriptengine.GraalScripts ($LISTENER_WHY)",
        )
        // The same imports are fine in a file of the folder that is neither the writer nor a listener.
        assertThat(SourceRules.importViolations(SourceFile("maestro3/executor/FlowExecution.kt", file.text))).isEmpty()
    }

    @Test
    fun `a listener in a folder inside executor is held to the same rule`() {
        val file = source(
            "maestro3/executor/listeners/EvidenceCaptureListener.kt",
            """
            import $M3.interpreter.ArtifactSink
            import $M3.loader.Loader
            import $M3.commands.RunFlowCommand
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/executor/listeners/EvidenceCaptureListener.kt imports $M3.loader.Loader ($LISTENER_WHY)",
            "maestro3/executor/listeners/EvidenceCaptureListener.kt imports $M3.commands.RunFlowCommand ($LISTENER_WHY)",
        )
    }

    @Test
    fun `a listener in a file not named for one is refused`() {
        val text = """
            class EvidenceCapture(private val sink: ArtifactSink) : Closeable, FlowListener {
                override suspend fun onStepFinished(event: StepFinished) = Unit
            }
            class Trace : StepEvidenceListener
            val quiet = object : FlowListener { }
            class Holder(val listeners: List<FlowListener>)
        """.trimIndent()

        assertThat(SourceRules.misnamedListeners(SourceFile("maestro3/executor/EvidenceCapture.kt", text))).containsExactly(
            "maestro3/executor/EvidenceCapture.kt: EvidenceCapture on line 1 ($LISTENER_NAME_WHY)",
            "maestro3/executor/EvidenceCapture.kt: Trace on line 4 ($LISTENER_NAME_WHY)",
            "maestro3/executor/EvidenceCapture.kt: object on line 5 ($LISTENER_NAME_WHY)",
        )
        assertThat(SourceRules.misnamedListeners(SourceFile("maestro3/interpreter/EventsListener.kt", text))).hasSize(3)
        assertThat(SourceRules.misnamedListeners(SourceFile("maestro3/executor/EvidenceCaptureListener.kt", text))).isEmpty()
        assertThat(SourceRules.misnamedListeners(SourceFile("maestro3/executor/listeners/TraceListener.kt", text))).isEmpty()
    }

    @Test
    fun `commands, script-engine and device-adapter may import a failure and an outcome from the contract, and not a flow`() {
        listOf("commands", "script-engine", "device-adapter").forEach { folder ->
            val file = source(
                "maestro3/$folder/Any.kt",
                """
                import $CONTRACT.Failure
                import $CONTRACT.ExpectationFailed
                import $CONTRACT.ScriptFailed
                import $CONTRACT.InternalError
                import $CONTRACT.FailureCodes
                import $CONTRACT.FailureCodes.SCRIPT_THREW
                import $CONTRACT.StepOutcome
                import $CONTRACT.StepOutcome.Failed
                import $CONTRACT.Diagnostic
                import $CONTRACT.FlowOptions
                import $CONTRACT.FlowFile
                import $CONTRACT.FlowInfo
                import $CONTRACT.FlowListener
                import $CONTRACT.StepFinished
                import $CONTRACT.*

                val options: $CONTRACT.FlowOptions? = null
                """,
            )

            assertThat(SourceRules.importViolations(file)).containsExactly(
                "maestro3/$folder/Any.kt imports $CONTRACT.FlowOptions",
                "maestro3/$folder/Any.kt imports $CONTRACT.FlowFile",
                "maestro3/$folder/Any.kt imports $CONTRACT.FlowInfo",
                "maestro3/$folder/Any.kt imports $CONTRACT.FlowListener",
                "maestro3/$folder/Any.kt imports $CONTRACT.StepFinished",
                "maestro3/$folder/Any.kt imports $CONTRACT.*",
                "maestro3/$folder/Any.kt names $CONTRACT.FlowOptions on line 17",
            )
        }
    }

    @Test
    fun `loader may import the flow file and its info from the contract, and not a listener or an event`() {
        val file = source(
            "maestro3/loader/FlowInfoMapping.kt",
            """
            import $CONTRACT.FlowFile
            import $CONTRACT.FlowInfo
            import $CONTRACT.CommandInfo
            import $CONTRACT.CommandIds
            import $CONTRACT.Diagnostic
            import $CONTRACT.InvalidFlowException
            import $CONTRACT.FlowListener
            import $CONTRACT.FlowEvent
            import $CONTRACT.FlowStarted
            import $CONTRACT.StepStarted
            import $CONTRACT.StepFinished
            import $CONTRACT.ArtifactWritten
            import $CONTRACT.FlowFinished
            import $CONTRACT.*
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.FlowListener ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.FlowEvent ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.FlowStarted ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.StepStarted ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.StepFinished ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.ArtifactWritten ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.FlowFinished ($LOADER_EVENTS_WHY)",
            "maestro3/loader/FlowInfoMapping.kt imports $CONTRACT.* ($LOADER_EVENTS_WHY)",
        )
    }

    @Test
    fun `device-adapter may import the clock and the platform`() {
        val file = source(
            "maestro3/device-adapter/DeviceCoreAdapter.kt",
            """
            import $M3.interpreter.Clock
            import $M3.interpreter.StepDevice
            import $M3.commands.DevicePlatform
            import $M3.interpreter.Caps
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/device-adapter/DeviceCoreAdapter.kt imports $M3.interpreter.Caps")
    }

    @Test
    fun `only the artifact writer may import what puts a file in the bundle`() {
        val text = """
            import maestro.utils.artifacts.ArtifactManifest
            import maestro.utils.artifacts.ArtifactKind
            import maestro.utils.TempFileHandler
            import maestro.utils.artifacts.ArtifactCollector
            import maestro.utils.artifacts.BundleLayout
            import maestro.utils.artifacts.ArtifactManifestWriter
            import maestro.utils.artifacts.*
        """.trimIndent()

        assertThat(SourceRules.importViolations(SourceFile("maestro3/executor/ArtifactWriter.kt", text))).isEmpty()
        listOf("maestro3/executor/FlowExecution.kt", "maestro3/executor/MaestroLogListener.kt").forEach { path ->
            assertThat(SourceRules.importViolations(SourceFile(path, text))).containsExactly(
                "$path imports maestro.utils.artifacts.ArtifactCollector ($BUNDLE_WHY)",
                "$path imports maestro.utils.artifacts.BundleLayout ($BUNDLE_WHY)",
                "$path imports maestro.utils.artifacts.ArtifactManifestWriter ($BUNDLE_WHY)",
                "$path imports maestro.utils.artifacts.* ($BUNDLE_WHY)",
            )
        }
    }

    @Test
    fun `a device-core, Graal, YAML or other-executor name written in full is refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            package $M3.interpreter

            import $M3.commands.Flow

            val device: $DEVICE_CORE.Device? = null
            val point = $DEVICE_CORE.ScreenPoint::class
            val context = org.graalvm.polyglot.Context.create()
            val load = org.snakeyaml.engine.v2.api.Load(settings)
            val old: maestro.orchestra.Orchestra? = null
            val other = maestro.flowexecutor.maestro2.Maestro2FlowExecutor()
            val flow: $M3.commands.Flow? = null
            val text = "$DEVICE_CORE.Screen" // org.graalvm.polyglot.Value
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/interpreter/Lifecycle.kt names $DEVICE_CORE.Device on line 5",
            "maestro3/interpreter/Lifecycle.kt names org.graalvm.polyglot.Context.create on line 7",
            "maestro3/interpreter/Lifecycle.kt names org.snakeyaml.engine.v2.api.Load on line 8",
            "maestro3/interpreter/Lifecycle.kt names maestro.orchestra.Orchestra on line 9",
            "maestro3/interpreter/Lifecycle.kt names maestro.flowexecutor.maestro2.Maestro2FlowExecutor on line 10",
        )
    }

    @Test
    fun `a commands name the device adapter may not import is refused written in full too`() {
        val file = source(
            "maestro3/device-adapter/Outcomes.kt",
            """
            val device: $DEVICE_CORE.Device? = null
            val step: $M3.commands.TapOnStep? = null
            val scope: $M3.commands.Scope? = null
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/device-adapter/Outcomes.kt names $M3.commands.Scope on line 3")
    }

    @Test
    fun `Maestro3FlowExecutor may name device-core's Device and no other file in executor may`() {
        val text = """
            import $DEVICE_CORE.Device
            import $DEVICE_CORE.Screen

            fun wrap(device: $DEVICE_CORE.Device) = device
        """.trimIndent()

        assertThat(SourceRules.importViolations(SourceFile("maestro3/executor/Maestro3FlowExecutor.kt", text)))
            .containsExactly("maestro3/executor/Maestro3FlowExecutor.kt imports $DEVICE_CORE.Screen")
        assertThat(SourceRules.importViolations(SourceFile("maestro3/executor/StepTraceListener.kt", text))).containsExactly(
            "maestro3/executor/StepTraceListener.kt imports $DEVICE_CORE.Device",
            "maestro3/executor/StepTraceListener.kt imports $DEVICE_CORE.Screen",
            "maestro3/executor/StepTraceListener.kt names $DEVICE_CORE.Device on line 4",
        )
    }

    @Test
    fun `a typealias to a device-core, Graal or YAML type is refused`() {
        val file = source(
            "maestro3/device-adapter/DeviceCoreAdapter.kt",
            """
            import $DEVICE_CORE.Device
            typealias ConnectedDevice = Device
            typealias FullName = $DEVICE_CORE.Screen
            typealias Handler = suspend (Device) -> Unit
            typealias Js = org.graalvm.polyglot.Value
            typealias Names = List<String>
            """,
        )

        assertThat(SourceRules.aliasedLibraryTypes(file)).containsExactly(
            "maestro3/device-adapter/DeviceCoreAdapter.kt: typealias ConnectedDevice on line 2 ($ALIAS_WHY)",
            "maestro3/device-adapter/DeviceCoreAdapter.kt: typealias FullName on line 3 ($ALIAS_WHY)",
            "maestro3/device-adapter/DeviceCoreAdapter.kt: typealias Handler on line 4 ($ALIAS_WHY)",
            "maestro3/device-adapter/DeviceCoreAdapter.kt: typealias Js on line 5 ($ALIAS_WHY)",
        )
    }

    @Test
    fun `a typealias in a file that imports every name of a YAML package is refused`() {
        val file = source(
            "maestro3/loader/YamlTree.kt",
            """
            import org.snakeyaml.engine.v2.nodes.*
            typealias Tree = Node
            """,
        )

        assertThat(SourceRules.aliasedLibraryTypes(file))
            .containsExactly("maestro3/loader/YamlTree.kt: typealias Tree on line 2 ($ALIAS_WHY)")
    }

    @Test
    fun `maestro3 importing maestro2 or maestro-orchestra is refused`() {
        FOLDERS.forEach { folder ->
            val file = source(
                "maestro3/$folder/Any.kt",
                """
                import maestro.flowexecutor.maestro2.Maestro2FlowExecutor
                import maestro.orchestra.Orchestra
                """,
            )

            assertThat(SourceRules.importViolations(file)).containsExactly(
                "maestro3/$folder/Any.kt imports maestro.flowexecutor.maestro2.Maestro2FlowExecutor",
                "maestro3/$folder/Any.kt imports maestro.orchestra.Orchestra",
            )
        }
    }

    @Test
    fun `an import that follows a comment or shares a line is still read`() {
        val file = source(
            "maestro3/loader/Decode.kt",
            """
            /* a comment */ import org.graalvm.polyglot.Context; import okhttp3.OkHttpClient as Client
            // import okio.Buffer
            """,
        )

        assertThat(SourceRules.importViolations(file)).containsExactly(
            "maestro3/loader/Decode.kt imports org.graalvm.polyglot.Context",
            "maestro3/loader/Decode.kt imports okhttp3.OkHttpClient",
        )
    }

    @Test
    fun `a Kotlin file in a folder with no rule is refused`() {
        val file = source("maestro3/helpers/Util.kt", "import kotlin.math.max")

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/helpers/Util.kt is in a folder that has no import rule")
    }

    // ---- banned calls

    @Test
    fun `System getenv, System getProperty, runBlocking and Thread sleep are refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            val home = System.getenv("HOME")
            val name = System.getProperty("os.name")
            val all = System.getProperties()
            fun go() = runBlocking { Thread.sleep(5) }
            """,
        )

        assertThat(SourceRules.bannedCalls(file)).containsExactly(
            "maestro3/interpreter/Lifecycle.kt: System.getenv on line 1 (the process environment is the caller's to pass in)",
            "maestro3/interpreter/Lifecycle.kt: System.getProperty on line 2 (system properties are the caller's to pass in)",
            "maestro3/interpreter/Lifecycle.kt: System.getProperties on line 3 (system properties are the caller's to pass in)",
            "maestro3/interpreter/Lifecycle.kt: runBlocking on line 4 (only an entry point may block a thread)",
            "maestro3/interpreter/Lifecycle.kt: Thread.sleep on line 4 (a wait suspends and never blocks a thread)",
        )
    }

    @Test
    fun `the working directory property is refused`() {
        val file = source("maestro3/loader/Loader.kt", "val key = \"user.dir\"")

        assertThat(SourceRules.bannedCalls(file)).containsExactly(
            "maestro3/loader/Loader.kt: \"user.dir\" on line 1 (the working directory is not the workspace)",
        )
    }

    @Test
    fun `a banned call inside a comment or a string is not`() {
        val quotes = "\"\"\""
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            // System.getenv("HOME")
            /* runBlocking { } /* a comment inside a comment */ Thread.sleep(5) */
            val text = "Thread.sleep(5) and \" System.getenv"
            val raw = ${quotes}runBlocking { "user" + ".dir" }$quotes
            val quote = '"'
            val notACall = runBlockingLater()
            """,
        )

        assertThat(SourceRules.bannedCalls(file)).isEmpty()
    }

    @Test
    fun `a banned call inside a string template is refused`() {
        val file = source("maestro3/executor/ExecutionLog.kt", "val text = \"home is \${System.getenv(\"HOME\")}\"")

        assertThat(SourceRules.bannedCalls(file)).containsExactly(
            "maestro3/executor/ExecutionLog.kt: System.getenv on line 1 (the process environment is the caller's to pass in)",
        )
    }

    @Test
    fun `a reference to System getenv and a sleep through TimeUnit are refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            val read: (String) -> String? = System::getenv
            val property = System::getProperty
            fun pause() = TimeUnit.SECONDS.sleep(1)
            fun wait(clock: Clock) = clock.sleep(5)
            """,
        )

        assertThat(SourceRules.bannedCalls(file)).containsExactly(
            "maestro3/interpreter/Lifecycle.kt: System.getenv on line 1 (the process environment is the caller's to pass in)",
            "maestro3/interpreter/Lifecycle.kt: System.getProperty on line 2 (system properties are the caller's to pass in)",
            "maestro3/interpreter/Lifecycle.kt: TimeUnit sleep on line 3 (a wait suspends and never blocks a thread)",
        )
    }

    @Test
    fun `System and Thread under another name are refused`() {
        val file = source(
            "maestro3/executor/ExecutionLog.kt",
            """
            import java.lang.System as Os
            import java.lang.Thread.sleep as pause
            val home = Os.getenv("HOME")
            """,
        )

        assertThat(SourceRules.bannedCalls(file)).containsExactly(
            "maestro3/executor/ExecutionLog.kt: java.lang.System on line 1 ($OWN_NAME_WHY)",
            "maestro3/executor/ExecutionLog.kt: java.lang.Thread on line 2 ($OWN_NAME_WHY)",
        )
    }

    // ---- raw file access

    @Test
    fun `java nio file Files outside the two files is refused and Path is not`() {
        val file = source(
            "maestro3/loader/Link.kt",
            """
            import java.nio.file.Path
            import java.nio.file.Files
            import java.nio.file.Paths
            import java.nio.file.FileSystems
            import java.io.FileNotFoundException
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/loader/Link.kt: java.nio.file.Files on line 2 ($FILES_WHY)",
            "maestro3/loader/Link.kt: java.nio.file.Paths on line 3 ($FILES_WHY)",
            "maestro3/loader/Link.kt: java.nio.file.FileSystems on line 4 ($FILES_WHY)",
        )
    }

    @Test
    fun `kotlin io path is refused`() {
        val file = source("maestro3/executor/ExecutionLog.kt", "import kotlin.io.path.exists")

        assertThat(SourceRules.rawFileAccess(file))
            .containsExactly("maestro3/executor/ExecutionLog.kt: kotlin.io.path.exists on line 1 ($FILES_WHY)")
    }

    @Test
    fun `an import of every name in a file package is refused`() {
        val file = source(
            "maestro3/executor/ExecutionLog.kt",
            """
            import java.io.*
            import java.nio.file.*
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/executor/ExecutionLog.kt: java.io.* on line 1 ($FILES_WHY)",
            "maestro3/executor/ExecutionLog.kt: java.nio.file.* on line 2 ($FILES_WHY)",
        )
    }

    @Test
    fun `Path of, toFile and toAbsolutePath are refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            val here = Path.of("flow.yaml")
            val file = here.toFile()
            val full = here
                .toAbsolutePath()
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/interpreter/Lifecycle.kt: Path.of on line 1 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: toFile on line 2 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: toAbsolutePath on line 4 ($FILES_WHY)",
        )
    }

    @Test
    fun `readText and writeText are refused`() {
        val file = source(
            "maestro3/script-engine/JsApi.kt",
            """
            val text = source.readText()
            fun save() = target.writeText(text)
            val bytes = source.readBytes()
            fun saveBytes() = target.writeBytes(bytes)
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/script-engine/JsApi.kt: readText on line 1 ($FILES_WHY)",
            "maestro3/script-engine/JsApi.kt: writeText on line 2 ($FILES_WHY)",
            "maestro3/script-engine/JsApi.kt: readBytes on line 3 ($FILES_WHY)",
            "maestro3/script-engine/JsApi.kt: writeBytes on line 4 ($FILES_WHY)",
        )
    }

    @Test
    fun `a function of ours named readBytes, with two arguments, is not a file read`() {
        val file = source(
            "maestro3/loader/Link.kt",
            """
            val bytes = workspaceFiles.readBytes(from, reference)
            val text = workspaceFiles.readText(from, nameOf(reference, folder))
            val raw = path.readBytes()
            val decoded = path.readText(Charsets.UTF_8)
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/loader/Link.kt: readBytes on line 3 ($FILES_WHY)",
            "maestro3/loader/Link.kt: readText on line 4 ($FILES_WHY)",
        )
    }

    @Test
    fun `a reference to toFile or readBytes is refused`() {
        val file = source(
            "maestro3/executor/FlowExecution.kt",
            """
            val files = paths.map(Path::toFile)
            val read = workspaceFiles::readBytes
            val text = Path::readText
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/executor/FlowExecution.kt: toFile on line 1 ($FILES_WHY)",
            "maestro3/executor/FlowExecution.kt: readBytes on line 2 ($FILES_WHY)",
            "maestro3/executor/FlowExecution.kt: readText on line 3 ($FILES_WHY)",
        )
    }

    @Test
    fun `a read through a URL, a channel or the path's own filesystem is refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            import java.io.RandomAccessFile
            import java.nio.channels.FileChannel
            import java.nio.file.FileSystem
            val stream = path.toUri().toURL().openStream()
            val real = path.toRealPath()
            val provider = path.fileSystem.provider()
            val same = path.getFileSystem()
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/interpreter/Lifecycle.kt: java.io.RandomAccessFile on line 1 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: java.nio.channels.FileChannel on line 2 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: java.nio.file.FileSystem on line 3 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: toUri on line 4 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: openStream on line 4 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: toRealPath on line 5 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: fileSystem on line 6 ($FILES_WHY)",
            "maestro3/interpreter/Lifecycle.kt: getFileSystem on line 7 ($FILES_WHY)",
        )
    }

    @Test
    fun `a file opened through okio, a print writer, a scanner or a zip is refused`() {
        val file = source(
            "maestro3/script-engine/ScriptHttp.kt",
            """
            import okio.Buffer
            import okio.FileSystem
            import okio.Path.Companion.toPath
            import okio.source
            import okio.sink
            import okio.*
            val log = java.io.PrintWriter("maestro.log")
            val out = java.io.PrintStream(name)
            val handler = java.util.logging.FileHandler("maestro.log")
            val scanner = java.util.Scanner(path)
            val zip = java.util.zip.ZipFile(name)
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/script-engine/ScriptHttp.kt: okio.FileSystem on line 2 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: okio.Path on line 3 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: okio.source on line 4 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: okio.sink on line 5 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: okio.* on line 6 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: java.io.PrintWriter on line 7 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: java.io.PrintStream on line 8 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: java.util.logging.FileHandler on line 9 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: java.util.Scanner on line 10 ($FILES_WHY)",
            "maestro3/script-engine/ScriptHttp.kt: java.util.zip.ZipFile on line 11 ($FILES_WHY)",
        )
    }

    @Test
    fun `a file stream is refused`() {
        val file = source(
            "maestro3/device-adapter/Evidence.kt",
            """
            import java.io.File
            import java.io.FileInputStream
            import java.io.FileReader
            import java.io.FileWriter
            val out = java.io.FileOutputStream("screenshot.png")
            """,
        )

        assertThat(SourceRules.rawFileAccess(file)).containsExactly(
            "maestro3/device-adapter/Evidence.kt: java.io.File on line 1 ($FILES_WHY)",
            "maestro3/device-adapter/Evidence.kt: java.io.FileInputStream on line 2 ($FILES_WHY)",
            "maestro3/device-adapter/Evidence.kt: java.io.FileReader on line 3 ($FILES_WHY)",
            "maestro3/device-adapter/Evidence.kt: java.io.FileWriter on line 4 ($FILES_WHY)",
            "maestro3/device-adapter/Evidence.kt: java.io.FileOutputStream on line 5 ($FILES_WHY)",
        )
    }

    @Test
    fun `WorkspaceFiles may use Files`() {
        val text = """
            import java.nio.file.Files
            fun read(path: Path) = Files.readAllBytes(path.toAbsolutePath())
        """

        assertThat(SourceRules.FILE_ACCESS_ALLOWED)
            .containsExactly("maestro3/loader/WorkspaceFiles.kt", "maestro3/executor/ArtifactWriter.kt")
        assertThat(SourceRules.rawFileAccess(source("maestro3/loader/WorkspaceFiles.kt", text))).isEmpty()
        assertThat(SourceRules.rawFileAccess(source("maestro3/executor/ArtifactWriter.kt", text))).isEmpty()
        assertThat(SourceRules.rawFileAccess(source("maestro3/loader/Loader.kt", text))).hasSize(2)
    }

    // ---- catch

    @Test
    fun `catch outside the allowed files is refused`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            fun go() {
                try {
                    start()
                } catch (e: IllegalStateException) {
                    stop()
                }
            }
            """,
        )

        assertThat(SourceRules.catchOutsideAllowedFiles(file))
            .containsExactly("maestro3/interpreter/Lifecycle.kt: catch on line 4 ($CATCH_WHY)")
    }

    @Test
    fun `catch with no space before the bracket is refused`() {
        val file = source("maestro3/commands/Evaluate.kt", "fun go() = try { start() } catch(e: Exception) { null }")

        assertThat(SourceRules.catchOutsideAllowedFiles(file))
            .containsExactly("maestro3/commands/Evaluate.kt: catch on line 1 ($CATCH_WHY)")
    }

    @Test
    fun `runCatching is refused`() {
        val file = source("maestro3/executor/MaestroLogListener.kt", "fun go() = runCatching { start() }.getOrNull()")

        assertThat(SourceRules.catchOutsideAllowedFiles(file))
            .containsExactly("maestro3/executor/MaestroLogListener.kt: runCatching on line 1 ($CATCH_WHY)")
    }

    @Test
    fun `the catch of a flow of values is refused`() {
        val file = source(
            "maestro3/executor/MaestroLogListener.kt",
            """
            fun quiet(events: Flow<Event>) = events
                .catch { log(it) }
            fun local() = catch { start() }
            """,
        )

        assertThat(SourceRules.catchOutsideAllowedFiles(file)).containsExactly(
            "maestro3/executor/MaestroLogListener.kt: catch on line 2 ($CATCH_WHY)",
            "maestro3/executor/MaestroLogListener.kt: catch on line 3 ($CATCH_WHY)",
        )
    }

    @Test
    fun `try with only finally is allowed`() {
        val file = source(
            "maestro3/interpreter/Lifecycle.kt",
            """
            // a catch (in a comment) is not a catch
            fun go() = try { start() } finally { stop("catch (this)") }
            """,
        )

        assertThat(SourceRules.catchOutsideAllowedFiles(file)).isEmpty()
    }

    @Test
    fun `catch in ExecuteStep is allowed`() {
        val text = "fun go() = try { start() } catch (e: Exception) { runCatching { stop() } }"

        assertThat(SourceRules.CATCH_ALLOWED.keys).containsExactly(
            "maestro3/device-adapter/",
            "maestro3/script-engine/",
            "maestro3/interpreter/ExecuteStep.kt",
            "maestro3/interpreter/Events.kt",
            "maestro3/loader/YamlTree.kt",
            "maestro3/loader/WorkspaceFiles.kt",
            "maestro3/executor/ArtifactWriter.kt",
            "maestro3/executor/FlowExecution.kt",
        )
        (CATCHING_FILES + "maestro3/interpreter/ExecuteStep.kt").forEach { path ->
            assertThat(SourceRules.catchOutsideAllowedFiles(source(path, text))).isEmpty()
        }
        assertThat(SourceRules.catchOutsideAllowedFiles(source("maestro3/interpreter/ExecuteStepHelpers.kt", text))).hasSize(2)
    }

    // ---- else over a sealed family

    @Test
    fun `else in a when over a command is refused`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            package $M3.interpreter

            import $M3.commands.FlowCommand
            import $M3.commands.TapOnCommand

            fun depth(command: FlowCommand) = when (command) {
                is TapOnCommand -> 1
                else -> 2
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES))
            .containsExactly("maestro3/interpreter/ExecuteStep.kt: else beside TapOnCommand in the when on line 6 ($ELSE_WHY)")
    }

    @Test
    fun `else beside a qualified branch is refused`() {
        val file = source(
            "maestro3/executor/StepTraceListener.kt",
            """
            import $CONTRACT.StepOutcome

            fun word(outcome: StepOutcome) = when (val it = outcome) {
                StepOutcome.Passed -> "passed"
                is StepOutcome.Skipped,
                is StepOutcome.Failed -> {
                    "failed"
                }
                else -> "other"
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).containsExactly(
            "maestro3/executor/StepTraceListener.kt: else beside StepOutcome.Passed in the when on line 3 ($ELSE_WHY)",
            "maestro3/executor/StepTraceListener.kt: else beside StepOutcome.Skipped in the when on line 3 ($ELSE_WHY)",
            "maestro3/executor/StepTraceListener.kt: else beside StepOutcome.Failed in the when on line 3 ($ELSE_WHY)",
        )
    }

    @Test
    fun `else beside a member of the file's own package is refused`() {
        val file = source(
            "maestro3/commands/Describe.kt",
            """
            package $M3.commands

            fun describe(step: DeviceStep) = when (step) {
                is TapOnStep -> "tap"
                else -> "step"
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES))
            .containsExactly("maestro3/commands/Describe.kt: else beside TapOnStep in the when on line 3 ($ELSE_WHY)")
    }

    @Test
    fun `else in a nested when over a step is refused and the outer when is not blamed`() {
        val file = source(
            "maestro3/device-adapter/DeviceCoreAdapter.kt",
            """
            import $M3.commands.*

            fun perform(platform: String, step: DeviceStep) = when (platform) {
                "android" -> when (step) {
                    is TapOnStep -> tap()
                    else -> nothing()
                }
                else -> nothing()
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES))
            .containsExactly("maestro3/device-adapter/DeviceCoreAdapter.kt: else beside TapOnStep in the when on line 4 ($ELSE_WHY)")
    }

    @Test
    fun `else in a when over device-core's AppCrashed is allowed`() {
        val file = source(
            "maestro3/device-adapter/Outcomes.kt",
            """
            package $M3.deviceadapter

            import dev.mobile.devicecore.prototype.api.AppCrashed

            fun failureFor(thrown: Throwable) = when (thrown) {
                is AppCrashed -> crashed()
                else -> unavailable()
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).isEmpty()
    }

    @Test
    fun `else beside device-core's AppCrashed is allowed in a file that imports the contract's under another name`() {
        val renamed = source(
            "maestro3/device-adapter/Outcomes.kt",
            """
            import dev.mobile.devicecore.prototype.api.AppCrashed
            import $CONTRACT.AppCrashed as CrashFailure

            fun failureFor(thrown: Throwable) = when (thrown) {
                is AppCrashed -> CrashFailure("app_crashed", "the app crashed")
                else -> null
            }
            """,
        )
        val everyName = source(
            "maestro3/device-adapter/Outcomes.kt",
            """
            import dev.mobile.devicecore.prototype.api.AppCrashed
            import $CONTRACT.*

            fun failureFor(thrown: Throwable) = when (thrown) {
                is AppCrashed -> null
                else -> null
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(renamed, FAMILIES)).isEmpty()
        assertThat(SourceRules.elseOverSealedFamily(everyName, FAMILIES)).isEmpty()
    }

    @Test
    fun `else beside a member imported under another name is refused`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $CONTRACT.AppCrashed as CrashFailure
            import $CONTRACT.StepOutcome as Outcome

            fun crashed(failure: Failure) = when (failure) {
                is CrashFailure -> true
                else -> false
            }
            fun failed(outcome: Outcome) = when (outcome) {
                is Outcome.Failed -> true
                else -> false
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).containsExactly(
            "maestro3/interpreter/ExecuteStep.kt: else beside CrashFailure in the when on line 4 ($ELSE_WHY)",
            "maestro3/interpreter/ExecuteStep.kt: else beside Outcome.Failed in the when on line 8 ($ELSE_WHY)",
        )
    }

    @Test
    fun `else in a when with no subject is allowed when no branch checks for a member`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $M3.commands.TapOnCommand

            fun depth(count: Int, text: Any) = when {
                count > 3 -> TapOnCommand(count)
                text is String -> null
                else -> null
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).isEmpty()
    }

    @Test
    fun `else in a when with no subject beside a check for a member is refused`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $M3.commands.TapOnCommand

            fun depth(command: Any, deep: Boolean) = when {
                deep && command is TapOnCommand -> 1
                else -> 2
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES))
            .containsExactly("maestro3/interpreter/ExecuteStep.kt: else beside TapOnCommand in the when on line 3 ($ELSE_WHY)")
    }

    @Test
    fun `else beside a branch with a guard is refused`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $M3.commands.TapOnCommand
            import $CONTRACT.StepOutcome

            fun depth(command: FlowCommand, deep: Boolean) = when (command) {
                is TapOnCommand if deep -> 1
                else -> 2
            }
            fun word(outcome: StepOutcome, loud: Boolean) = when (outcome) {
                StepOutcome.Passed if loud -> "PASSED"
                else if loud -> "OTHER"
                else -> "other"
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).containsExactly(
            "maestro3/interpreter/ExecuteStep.kt: else beside TapOnCommand in the when on line 4 ($ELSE_WHY)",
            "maestro3/interpreter/ExecuteStep.kt: else beside StepOutcome.Passed in the when on line 8 ($ELSE_WHY)",
        )
    }

    @Test
    fun `else in a when over strings is allowed`() {
        val file = source(
            "maestro3/loader/Decode.kt",
            """
            import $M3.commands.TapOnCommand

            fun decode(name: String) = when (name) {
                "tapOn" -> TapOnCommand(name)
                in listOf("a", "b") -> { other -> TapOnCommand(other) }
                else -> null
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).isEmpty()
    }

    @Test
    fun `a when over a command with no else is allowed`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $M3.commands.TapOnCommand

            fun depth(command: FlowCommand) = when (command) {
                is TapOnCommand -> 1
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).isEmpty()
    }

    @Test
    fun `the members of a family are found from their declarations`() {
        val file = source(
            "maestro3/commands/FlowCommands.kt",
            """
            package $M3.commands

            sealed interface FlowCommand
            sealed interface DeviceCommand : FlowCommand
            data class TapOnCommand(
                val element: Element,
                val retry: Boolean = true,
            ) : DeviceCommand
            class RunFlowCommand(val path: String) : Described(), ControlCommand {
                val commands: List<FlowCommand> = emptyList()
            }
            data object BackCommand : DeviceCommand
            class Element(val text: String) : Comparable<Element>
            // class Hidden : DeviceCommand
            """,
        )

        assertThat(SourceRules.sealedFamilyMembers(listOf(file), setOf("FlowCommand", "ControlCommand", "DeviceCommand"))).containsExactly(
            "DeviceCommand", "$M3.commands",
            "TapOnCommand", "$M3.commands",
            "RunFlowCommand", "$M3.commands",
            "BackCommand", "$M3.commands",
        )
    }

    @Test
    fun `the cases nested in a sealed interface are found`() {
        val file = source(
            "contract/StepOutcome.kt",
            """
            package $CONTRACT

            sealed interface StepOutcome {
                data object Passed : StepOutcome
                data class Failed(val failure: Failure) : StepOutcome
            }
            """,
        )

        assertThat(SourceRules.sealedFamilyMembers(listOf(file), setOf("StepOutcome")))
            .containsExactly("Passed", CONTRACT, "Failed", CONTRACT)
    }

    @Test
    fun `a member declared through an interface between it and the family is found`() {
        val steps = source(
            "maestro3/commands/DeviceSteps.kt",
            """
            package $M3.commands

            sealed interface DeviceStep
            data class SwipeStep(val from: String) : GestureStep
            """,
        )
        val gestures = source(
            "maestro3/commands/Gestures.kt",
            """
            package $M3.commands

            sealed interface GestureStep : DeviceStep
            sealed interface Unrelated
            data object Other : Unrelated
            """,
        )

        assertThat(SourceRules.sealedFamilyMembers(listOf(steps, gestures), setOf("DeviceStep")))
            .containsExactly("GestureStep", "$M3.commands", "SwipeStep", "$M3.commands")
    }

    @Test
    fun `a member with a private or annotated constructor is found`() {
        val file = source(
            "maestro3/commands/DeviceSteps.kt",
            """
            package $M3.commands

            class LaunchAppStep private constructor(val appId: String) : DeviceStep
            class TapOnStep @JvmOverloads internal constructor(val text: String, val repeat: Int = 1) : DeviceStep
            """,
        )

        assertThat(SourceRules.sealedFamilyMembers(listOf(file), setOf("DeviceStep")))
            .containsExactly("LaunchAppStep", "$M3.commands", "TapOnStep", "$M3.commands")
    }

    // ---- Expr

    @Test
    fun `reading a Literal's value outside the evaluator is refused`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $M3.commands.Expr

            fun text(expr: Expr<String>) = if (expr is Literal) expr.value else null
            fun script(expr: Expr<String>) = (expr as Script).source
            fun template(parts: List<String>) = TextTemplate(parts)
            val scripts: Scripts = TODO("Scripts, ScriptOutcome and a Literal in a string are other names")
            """,
        )

        assertThat(SourceRules.exprReadOutsideEvaluator(file)).containsExactly(
            "maestro3/interpreter/ExecuteStep.kt: Literal on line 3 ($EXPR_WHY)",
            "maestro3/interpreter/ExecuteStep.kt: Script on line 4 ($EXPR_WHY)",
            "maestro3/interpreter/ExecuteStep.kt: TextTemplate on line 5 ($EXPR_WHY)",
        )
    }

    @Test
    fun `the evaluator's own files may read an Expr`() {
        val text = "fun <T> read(expr: Expr<T>) = when (expr) { is Literal -> expr.value; is Script -> expr.source; is TextTemplate -> expr.parts }"

        listOf("maestro3/commands/Expr.kt", "maestro3/commands/Evaluate.kt", "maestro3/commands/Describe.kt").forEach { path ->
            assertThat(SourceRules.exprReadOutsideEvaluator(source(path, text))).isEmpty()
        }
        assertThat(SourceRules.exprReadOutsideEvaluator(source("maestro3/commands/Scope.kt", text))).hasSize(3)
    }

    @Test
    fun `the loader may construct a Literal and may not match on one`() {
        val file = source(
            "maestro3/loader/FieldDecoders.kt",
            """
            import $M3.commands.Literal
            import $M3.commands.Script

            fun number(text: String) = if (text.startsWith("$")) Script(text) else Literal(text.toInt())
            fun isPlain(expr: Any) = expr is Literal
            fun peek(text: String) = Literal (text).value
            fun source(text: String) = Script(nested(text)).source
            fun typed(text: String): Literal<String> = Literal(text)
            """,
        )

        assertThat(SourceRules.exprReadOutsideEvaluator(file)).containsExactly(
            "maestro3/loader/FieldDecoders.kt: Literal on line 5 ($LOADER_EXPR_WHY)",
            "maestro3/loader/FieldDecoders.kt: .value on line 6 ($LOADER_EXPR_WHY)",
            "maestro3/loader/FieldDecoders.kt: .source on line 7 ($LOADER_EXPR_WHY)",
            "maestro3/loader/FieldDecoders.kt: Literal on line 8 ($LOADER_EXPR_WHY)",
        )
    }

    @Test
    fun `the loader may not read a value, a source or parts through an inferred type`() {
        val file = source(
            "maestro3/loader/Decode.kt",
            """
            import $M3.commands.Literal

            fun number(text: String): Int {
                val literal = Literal(text.toInt())
                return literal.value
            }
            fun source(script: Any) = built(script)?.source
            fun parts() = template()
                .parts
            fun reader() = Holder::value
            val named = Holder(value = 1, source = "a", parts = emptyList())
            """,
        )

        assertThat(SourceRules.exprReadOutsideEvaluator(file)).containsExactly(
            "maestro3/loader/Decode.kt: .value on line 5 ($LOADER_EXPR_WHY)",
            "maestro3/loader/Decode.kt: .source on line 7 ($LOADER_EXPR_WHY)",
            "maestro3/loader/Decode.kt: .parts on line 9 ($LOADER_EXPR_WHY)",
            "maestro3/loader/Decode.kt: .value on line 10 ($LOADER_EXPR_WHY)",
        )
    }

    @Test
    fun `the loader may not import a case of Expr under another name`() {
        val file = source(
            "maestro3/loader/Decode.kt",
            """
            import $M3.commands.Literal as L
            import $M3.commands.Script
            import $M3.commands.TextTemplate as Template

            fun isPlain(expr: Any) = expr is L
            """,
        )

        assertThat(SourceRules.exprReadOutsideEvaluator(file)).containsExactly(
            "maestro3/loader/Decode.kt: Literal as L on line 1 ($LOADER_EXPR_WHY)",
            "maestro3/loader/Decode.kt: TextTemplate as Template on line 3 ($LOADER_EXPR_WHY)",
        )
    }

    @Test
    fun `YamlTree may read a node's value`() {
        val file = source(
            "maestro3/loader/YamlTree.kt",
            """
            import org.snakeyaml.engine.v2.nodes.ScalarNode

            fun text(node: ScalarNode) = node.value
            fun pairs(map: Map<String, String>) = map.entries.map { it.key to it.value }
            fun other(thing: Thing) = thing.source + thing?.parts
            """,
        )

        assertThat(SourceRules.exprReadOutsideEvaluator(file)).isEmpty()
    }

    @Test
    fun `YamlTree may not name Expr or one of its cases`() {
        val file = source(
            "maestro3/loader/YamlTree.kt",
            """
            import $M3.commands.Expr
            import $M3.commands.Literal as L
            import $M3.commands.Script

            fun plain(text: String) = Literal(text)
            fun template(parts: List<String>): Expr<String> = TextTemplate(parts)
            val scripts: Scripts = TODO("Scripts and an Expr in a string are other names")
            """,
        )

        assertThat(SourceRules.exprReadOutsideEvaluator(file)).containsExactly(
            "maestro3/loader/YamlTree.kt: Expr on line 1 ($YAML_EXPR_WHY)",
            "maestro3/loader/YamlTree.kt: Literal on line 2 ($YAML_EXPR_WHY)",
            "maestro3/loader/YamlTree.kt: Script on line 3 ($YAML_EXPR_WHY)",
            "maestro3/loader/YamlTree.kt: Literal on line 5 ($YAML_EXPR_WHY)",
            "maestro3/loader/YamlTree.kt: Expr on line 6 ($YAML_EXPR_WHY)",
            "maestro3/loader/YamlTree.kt: TextTemplate on line 6 ($YAML_EXPR_WHY)",
        )
    }

    // ---- packages, and what the rules leave alone

    @Test
    fun `script-engine is the package scriptengine`() {
        assertThat(SourceRules.packageFor("maestro3/script-engine/GraalScripts.kt")).isEqualTo("$M3.scriptengine")
        assertThat(SourceRules.packageFor("maestro3/device-adapter/DeviceCoreAdapter.kt")).isEqualTo("$M3.deviceadapter")
        assertThat(SourceRules.packageFor("contract/Failure.kt")).isEqualTo(CONTRACT)
        assertThat(SourceRules.packageFor("Root.kt")).isEqualTo("maestro.flowexecutor")
    }

    @Test
    fun `a hyphen is dropped only from the name of a component folder`() {
        assertThat(SourceRules.packageFor("con-tract/Failure.kt")).isEqualTo("maestro.flowexecutor.con-tract")
        assertThat(SourceRules.packageFor("maestro-3/commands/Flow.kt")).isEqualTo("maestro.flowexecutor.maestro-3.commands")
        assertThat(SourceRules.packageFor("maestro3/script-engine/js-api/JsApi.kt")).isEqualTo("$M3.scriptengine.js-api")
        assertThat(SourceRules.packageFor("maestro3/comm-ands/Flow.kt")).isEqualTo("$M3.comm-ands")
    }

    @Test
    fun `a top-level folder that is not the contract or an executor is refused`() {
        assertThat(SourceRules.unexpectedTopLevelEntries(listOf("contract", "maestro2", "maestro3"))).isEmpty()
        assertThat(SourceRules.unexpectedTopLevelEntries(listOf("contract", "con-tract", "maestro-3", "maestro3", "Loose.kt")))
            .containsExactly("con-tract", "maestro-3", "Loose.kt")
    }

    @Test
    fun `a file outside maestro3 is not checked`() {
        val file = source(
            "contract/Failure.kt",
            """
            import org.graalvm.polyglot.Context
            import java.nio.file.Files
            import $CONTRACT.StepOutcome
            fun go(outcome: StepOutcome) = try { runBlocking { } } catch (e: Exception) { Literal(1).value }
            fun word(outcome: StepOutcome) = when (outcome) {
                is StepOutcome.Failed -> 1
                else -> 2
            }
            """,
        )

        assertThat(SourceRules.importViolations(file)).isEmpty()
        assertThat(SourceRules.bannedCalls(file)).isEmpty()
        assertThat(SourceRules.rawFileAccess(file)).isEmpty()
        assertThat(SourceRules.catchOutsideAllowedFiles(file)).isEmpty()
        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).isEmpty()
        assertThat(SourceRules.exprReadOutsideEvaluator(file)).isEmpty()
        assertThat(SourceRules.aliasedLibraryTypes(SourceFile("contract/Failure.kt", "typealias Js = org.graalvm.polyglot.Value"))).isEmpty()
    }

    // ---- what only some files may write

    @Test
    fun `a WorkspaceFiles built outside the loader and the execution is refused`() {
        val file = source(
            "maestro3/executor/MaestroLogListener.kt",
            """
            val files: WorkspaceFiles = WorkspaceFiles(root)
            val other = loader.WorkspaceFiles (root.parent)
            """,
        )

        assertThat(SourceRules.confinedUses(file)).containsExactly(
            "maestro3/executor/MaestroLogListener.kt: WorkspaceFiles( on line 1 ($WORKSPACE_WHY)",
            "maestro3/executor/MaestroLogListener.kt: WorkspaceFiles( on line 2 ($WORKSPACE_WHY)",
        )
    }

    @Test
    fun `the loader and the execution build a WorkspaceFiles, and its own file declares it`() {
        val building = "val files = WorkspaceFiles(flowFile.workspaceRoot)"

        assertThat(SourceRules.confinedUses(source("maestro3/loader/Loader.kt", building))).isEmpty()
        assertThat(SourceRules.confinedUses(source("maestro3/executor/FlowExecution.kt", building))).isEmpty()
        assertThat(SourceRules.confinedUses(source("maestro3/loader/WorkspaceFiles.kt", "class WorkspaceFiles(root: Path)"))).isEmpty()
    }

    @Test
    fun `naming WorkspaceFiles without building one is fine`() {
        val file = source(
            "maestro3/loader/Link.kt",
            """
            // WorkspaceFiles(root) in a comment
            fun link(files: WorkspaceFiles) = "WorkspaceFiles(root)"
            """,
        )

        assertThat(SourceRules.confinedUses(file)).isEmpty()
    }

    @Test
    fun `a FlowExecution built outside Maestro3FlowExecutor is refused`() {
        val building = """
            val result = FlowExecutionResult(verdict, failure, manifest)
            val execution = FlowExecution(flowFile, options, listeners, clock, device)
        """

        assertThat(SourceRules.confinedUses(source("maestro3/executor/Maestro3FlowExecutor.kt", building))).isEmpty()
        assertThat(SourceRules.confinedUses(source("maestro3/executor/FlowExecution.kt", "internal class FlowExecution(\n)"))).isEmpty()
        assertThat(SourceRules.confinedUses(source("maestro3/executor/StepTraceListener.kt", building)))
            .containsExactly("maestro3/executor/StepTraceListener.kt: FlowExecution( on line 2 ($EXECUTION_WHY)")
    }

    @Test
    fun `the file a script reads from is set only in ExecuteStep`() {
        val setting = """
            val inFlow = scope.copy(script = scope.script.copy(mentioningFile = flow.mentioningFile))
            val made = ScriptScope(env, flow.mentioningFile)
            val same = scope.script.mentioningFile == flow.mentioningFile
        """

        assertThat(SourceRules.confinedUses(source("maestro3/interpreter/ExecuteStep.kt", setting))).isEmpty()
        assertThat(SourceRules.confinedUses(source("maestro3/interpreter/Lifecycle.kt", setting))).containsExactly(
            "maestro3/interpreter/Lifecycle.kt: mentioningFile = on line 1 ($MENTIONING_WHY)",
            "maestro3/interpreter/Lifecycle.kt: ScriptScope( on line 2 ($MENTIONING_WHY)",
        )
    }

    @Test
    fun `the loader puts a mentioning file on what it loads and builds no ScriptScope`() {
        val file = source(
            "maestro3/loader/Link.kt",
            """
            val flow = Flow(header, commands, files, mentioningFile = workspaceFiles.mentioningFile(path))
            val scope = ScriptScope(emptyMap(), flow.mentioningFile)
            """,
        )

        assertThat(SourceRules.confinedUses(file))
            .containsExactly("maestro3/loader/Link.kt: ScriptScope( on line 2 ($MENTIONING_WHY)")
    }

    @Test
    fun `ScriptScope is declared in commands, and a file outside maestro3 is not checked`() {
        val declared =
            source("maestro3/commands/Scope.kt", "data class ScriptScope(val env: Map<String, String>, val mentioningFile: MentioningFile)")
        val outside =
            source("maestro2/Maestro2FlowExecutor.kt", "val files = WorkspaceFiles(root); val scope = ScriptScope(env, file)")

        assertThat(SourceRules.confinedUses(declared)).isEmpty()
        assertThat(SourceRules.confinedUses(outside)).isEmpty()
    }

    /** A source file whose text is [text] without its indent, so line 1 is the first line written. */
    private fun source(path: String, text: String) = SourceFile(path, text.trimIndent())

    private companion object {
        const val M3 = "maestro.flowexecutor.maestro3"
        const val CONTRACT = "maestro.flowexecutor.contract"
        const val DEVICE_CORE = "dev.mobile.devicecore.prototype.api"

        val FOLDERS = listOf("commands", "loader", "interpreter", "script-engine", "device-adapter", "executor")

        /** One file for each entry of the catch table other than `ExecuteStep.kt`. */
        val CATCHING_FILES = listOf(
            "maestro3/device-adapter/Outcomes.kt",
            "maestro3/script-engine/GraalScripts.kt",
            "maestro3/interpreter/Events.kt",
            "maestro3/loader/YamlTree.kt",
            "maestro3/loader/WorkspaceFiles.kt",
            "maestro3/executor/ArtifactWriter.kt",
            "maestro3/executor/FlowExecution.kt",
        )

        val FAMILIES = mapOf(
            "TapOnCommand" to "$M3.commands",
            "TapOnStep" to "$M3.commands",
            "Passed" to CONTRACT,
            "Skipped" to CONTRACT,
            "Failed" to CONTRACT,
            "AppCrashed" to CONTRACT,
        )

        const val FILES_WHY = "only loader/WorkspaceFiles.kt and executor/ArtifactWriter.kt touch files"
        const val CATCH_WHY = "a catch belongs where a failure gets its type"
        const val ELSE_WHY = "a new member has to fail to compile until this when handles it"
        const val EXPR_WHY = "an Expr is read only by the evaluator"
        const val LOADER_EXPR_WHY = "the loader may construct an Expr and never read one"
        const val YAML_EXPR_WHY = "loader/YamlTree.kt reads YAML nodes, so it may read a value and may not name an Expr"
        const val LOADER_WHY = "the loader does not execute scripts"
        const val LOADER_EVENTS_WHY = "the loader reads a flow and sends no events"
        const val BUNDLE_WHY = "only the artifact writer puts a file in the bundle"
        const val LISTENER_NAME_WHY = "a listener is in executor, in a file named *Listener.kt, so the listener rule reads it"
        const val WRITER_WHY = "the artifact writer does not know where the workspace is"
        const val LISTENER_WHY = "a shipped listener does not know control flow"
        const val ALIAS_WHY = "a device-core, Graal or YAML type keeps its own name, so the rules can see it"
        const val WORKSPACE_WHY = "whoever builds a WorkspaceFiles chooses the root it reads under"
        const val EXECUTION_WHY = "an execution starts in Maestro3FlowExecutor and nowhere else"
        const val MENTIONING_WHY = "the file a script's upload is resolved from is set in one place"
        const val OWN_NAME_WHY = "System and Thread are used by their own names, so the banned calls can be seen"
    }
}
