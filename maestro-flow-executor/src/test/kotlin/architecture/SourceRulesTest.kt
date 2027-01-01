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
            import $M3.commands.FlowCommand
            """,
        )

        assertThat(SourceRules.importViolations(file))
            .containsExactly("maestro3/script-engine/GraalScripts.kt imports $M3.commands.FlowCommand")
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
            "maestro3/executor/Maestro3FlowExecutor.kt",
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
            .containsExactly("maestro3/executor/Maestro3FlowExecutor.kt imports $DEVICE_CORE.Device")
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
    fun `else in a when with no subject is allowed`() {
        val file = source(
            "maestro3/interpreter/ExecuteStep.kt",
            """
            import $M3.commands.TapOnCommand

            fun depth(command: Any) = when {
                command is TapOnCommand -> 1
                else -> 2
            }
            """,
        )

        assertThat(SourceRules.elseOverSealedFamily(file, FAMILIES)).isEmpty()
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

        assertThat(SourceRules.sealedFamilyMembers(file, setOf("FlowCommand", "ControlCommand", "DeviceCommand"))).containsExactly(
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

        assertThat(SourceRules.sealedFamilyMembers(file, setOf("StepOutcome")))
            .containsExactly("Passed", CONTRACT, "Failed", CONTRACT)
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
            "maestro3/loader/FieldDecoders.kt: Literal on line 6 ($LOADER_EXPR_WHY)",
            "maestro3/loader/FieldDecoders.kt: Script on line 7 ($LOADER_EXPR_WHY)",
            "maestro3/loader/FieldDecoders.kt: Literal on line 8 ($LOADER_EXPR_WHY)",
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
    }
}
