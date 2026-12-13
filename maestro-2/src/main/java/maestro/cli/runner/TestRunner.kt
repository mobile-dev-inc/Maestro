package maestro.cli.runner

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.get
import kotlinx.coroutines.runBlocking
import maestro.Maestro
import maestro.MaestroException
import maestro.device.Device
import maestro.cli.report.FlowAIOutput
import maestro.cli.report.TestDebugReporter
import maestro.cli.runner.resultview.ResultView
import maestro.cli.runner.resultview.UiState
import maestro.cli.util.PrintUtils
import maestro.cli.view.ErrorViewUtils
import maestro.orchestra.debug.FlowDebugOutput
import maestro.orchestra.util.Env.withEnv
import maestro.orchestra.util.Env.withDefaultEnvVars
import maestro.orchestra.util.Env.withInjectedShellEnvVars
import maestro.orchestra.yaml.YamlCommandReader
import org.slf4j.LoggerFactory
import java.io.File
import java.nio.file.Path

/**
 * Knows how to run a single Maestro flow.
 */
object TestRunner {

    private val logger = LoggerFactory.getLogger(TestRunner::class.java)

    /**
     * Runs a single flow, one-shot style.
     *
     * If the flow generates artifacts, they should be placed in [debugOutputPath].
     */
    fun runSingle(
        maestro: Maestro,
        device: Device?,
        flowFile: File,
        env: Map<String, String>,
        resultView: ResultView,
        debugOutputPath: Path,
        analyze: Boolean = false,
        apiKey: String? = null,
        deviceId: String?,
    ): Int {
        val debugOutput = FlowDebugOutput()
        var aiOutput = FlowAIOutput(
            flowName = flowFile.nameWithoutExtension,
            flowFile = flowFile,
        )

        val updatedEnv = env
            .withInjectedShellEnvVars()
            .withDefaultEnvVars(flowFile, deviceId)

        val commands = YamlCommandReader.readCommands(flowFile.toPath()).withEnv(updatedEnv)
        val flowName = YamlCommandReader.getConfig(commands)?.name ?: flowFile.nameWithoutExtension
        aiOutput = aiOutput.copy(flowName = flowName)
        logger.info("Running flow ${flowFile.name}...")

        // Per-flow folder ArtifactsGenerator writes the bundle into (see BundleLayout).
        val flowDir = TestDebugReporter.createFlowDir(debugOutputPath, flowName)

        val result = runCatching(resultView, maestro) {
            runBlocking {
                MaestroCommandRunner.runCommands(
                    flowName = flowName,
                    maestro = maestro,
                    device = device,
                    view = resultView,
                    commands = commands,
                    debugOutput = debugOutput,
                    aiOutput = aiOutput,
                    analyze = analyze,
                    apiKey = apiKey,
                    artifactsDir = flowDir,
                )
            }
        }

        TestDebugReporter.saveSuggestions(outputs = listOf(aiOutput), path = debugOutputPath)

        debugOutput.exception?.let { printFlowError(it) }

        return if (result.get()?.success == true) 0 else 1
    }

    private fun printFlowError(exception: MaestroException) {
        PrintUtils.err(exception.message)
        val debugMessage = when (exception) {
            is MaestroException.AssertionFailure -> exception.debugMessage
            is MaestroException.HideKeyboardFailure -> exception.debugMessage
            is MaestroException.DriverTimeout -> exception.debugMessage
            else -> null
        }
        if (debugMessage != null) PrintUtils.err(debugMessage)
    }

    private fun <T> runCatching(
        view: ResultView,
        maestro: Maestro,
        block: () -> T,
    ): Result<T, Exception> {
        return try {
            Ok(block())
        } catch (e: Exception) {
            logger.error("Failed to run flow", e)
            val message = ErrorViewUtils.exceptionToMessage(e)

            if (!runBlocking { maestro.isShutDown() }) {
                view.setState(
                    UiState.Error(
                        message = message
                    )
                )
            }
            return Err(e)
        }
    }
}
