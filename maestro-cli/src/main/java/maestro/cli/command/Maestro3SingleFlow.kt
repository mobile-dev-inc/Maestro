package maestro.cli.command

import maestro.flowexecutor.contract.FlowExecutionResult
import maestro.flowexecutor.contract.FlowFile
import maestro.flowexecutor.contract.FlowListener
import maestro.flowexecutor.contract.FlowOptions
import maestro.flowexecutor.maestro3.commands.DevicePlatform
import java.nio.file.Path

internal class Maestro3Request(
    val flow: Path,
    val platform: String?,
    val udid: String?,
    val env: Map<String, String>,
    val outputRoot: Path,
)

internal sealed interface Maestro3Plan {
    class Run(val flowFile: FlowFile, val options: FlowOptions, val platform: DevicePlatform, val udid: String?) : Maestro3Plan

    class Refuse(val message: String) : Maestro3Plan
}

@Suppress("UNUSED_PARAMETER")
internal fun planMaestro3(request: Maestro3Request): Maestro3Plan = Maestro3Plan.Refuse("not built")

@Suppress("UNUSED_PARAMETER")
internal fun stepLines(out: Appendable): FlowListener = object : FlowListener {}

@Suppress("UNUSED_PARAMETER")
internal fun resultLines(result: FlowExecutionResult, outputDir: Path): List<String> = emptyList()
